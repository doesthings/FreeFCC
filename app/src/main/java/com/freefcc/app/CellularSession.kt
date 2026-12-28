package com.freefcc.app

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay

internal interface CellularLink {
    fun readMode(): WlmProbe.LinkMode
    fun readSetting(): String
    fun setSetting(value: String): Boolean
    fun write(frame: ByteArray): Boolean
    /** CE restore frames use the CE transport path (TCP on RM510/RM700, WLM datagram elsewhere). */
    fun writeCeFrame(frame: ByteArray): Boolean = write(frame)
}

/** Uses only the app's existing permissions. Never starts or stops controller services. */
internal class ControllerCellularLink(
    private val transport: DumlTransport,
    private val model: String = ""
) : CellularLink {
    private val setting = "dbg.wlm_link_ctrl"
    private val tcpOnly get() = model.equals("rm510", true) || model.equals("rm700", true)
    override fun readMode() = WlmProbe.read()
    override fun write(frame: ByteArray) = transport.writeCellular(frame)
    override fun writeCeFrame(frame: ByteArray): Boolean =
        if (tcpOnly) transport.writeTcpOnce(frame) else transport.writeWlmDatagram(frame)
    override fun readSetting() = propertyCommand("/system/bin/getprop", setting).orEmpty()
    override fun setSetting(value: String): Boolean {
        require(value == "0" || value == "1")
        return propertyCommand("/system/bin/setprop", setting, value) != null && readSetting() == value
    }

    private fun propertyCommand(vararg command: String): String? = try {
        val process = ProcessBuilder(*command).redirectErrorStream(true).start()
        try {
            if (process.waitFor(1, TimeUnit.SECONDS) && process.exitValue() == 0) {
                process.inputStream.bufferedReader().use { it.readLine().orEmpty().trim() }
            } else null
        } finally {
            process.destroy()
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}

/** One explicitly confirmed operation. Never schedules autonomous radio writes. */
internal class CellularSession(
    private val link: CellularLink,
    private val holdFcc: (Boolean) -> Unit,
    private val pause: suspend (Long) -> Unit = { delay(it) }
) {
    data class Result(
        val verified: Boolean,
        val mode: WlmProbe.LinkMode,
        val message: String,
        val requestSent: Boolean = false
    )

    companion object {
        fun validSerial(value: String) = value.length == 20 && value.all { it in '0'..'9' || it in 'A'..'Z' }
    }

    suspend fun change(serial: String, enable: Boolean): Result {
        if (!validSerial(serial)) return Result(false, WlmProbe.LinkMode.UNKNOWN, "Check the 20-character aircraft serial.")
        val builder = DumlBuilder()
        holdFcc(true)
        if (enable) {
            val region = byteArrayOf(67,78,0,0,67,78,0,0,1,0)
            val steps = listOf(
                DumlFrame(130,32,16,88,18,byteArrayOf(3,1,0)),
                DumlFrame(130,32,0,0,31,byteArrayOf(0,0,1)),
                DumlFrame(130,32,7,48,9,region),
                DumlFrame(130,32,7,48,9,region),
                DumlFrame(130,32,16,88,18,byteArrayOf(3,1,0))
            )
            repeat(2) { round ->
                // Send every frame even if one write fails; the radio may
                // still accept the rest. The request step is what matters.
                for (frame in steps) {
                    link.write(builder.buildFrame(frame))
                    pause(30)
                }
                pause(if (round == 0) 200 else 2000)
            }
        }
        // Best effort, matching the plan step: set link control and settle.
        link.setSetting("1")
        pause(2000)
        return sendAndVerify(builder, serial, enable)
    }

    private suspend fun sendAndVerify(
        builder: DumlBuilder, serial: String, enable: Boolean
    ): Result {
        val payload = ByteArray(23)
        payload[2] = if (enable) 1 else 0
        serial.toByteArray(Charsets.US_ASCII).copyInto(payload, 3)
        val request = builder.buildFrame(DumlFrame(2, 0, 81, 26, 238, payload))
        val count = if (enable) 3 else 1
        var sent = false
        var cleanupOk = true
        try {
            for (index in 0 until count) {
                if (link.write(request)) sent = true
                pause(10)
                if (index + 1 < count) pause(2000)
            }
        } finally {
            // The stop plan restores link control right after its final
            // request, independent of the result.
            if (!enable) cleanupOk = link.setSetting("0")
        }
        val target = if (enable) WlmProbe.LinkMode.HYBRID else WlmProbe.LinkMode.SDR
        var mode = WlmProbe.LinkMode.UNKNOWN
        val polls = if (enable) 4 else 1
        for (attempt in 1..polls) {
            pause(if (enable) 500 else 600)
            mode = link.readMode()
            if (mode == target) break
        }
        if (!sent) {
            return Result(false, mode,
                "4G ${if (enable) "request" else "stop request"} could not be sent. Check the controller link and the radio region before flight.")
        }
        if (!enable) {
            if (mode == WlmProbe.LinkMode.SDR) {
                holdFcc(false)
                val cleanup = if (cleanupOk) "" else " Link control could not be cleared."
                return Result(true, mode, "SDR confirmed.$cleanup Check the region before flight.", requestSent = true)
            }
            return Result(true, mode,
                "4G stop sent; link state not confirmed (" +
                    ApplyPolicy.describeLinkMode(mode) + ")." +
                    if (cleanupOk) "" else " Link control could not be cleared.",
                requestSent = true)
        }
        return if (mode == WlmProbe.LinkMode.HYBRID) {
            Result(true, mode, "HYBRID confirmed. Check signal and region before flight.", requestSent = true)
        } else {
            Result(true, mode,
                "4G activation sent; link state not confirmed (" +
                    ApplyPolicy.describeLinkMode(mode) + "). Check the link and region before flight.",
                requestSent = true)
        }
    }

    /**
     * Restores the CE region after 4G is turned off: the five-frame region
     * block with the DE descriptor, two rounds at 30 ms / 200 ms.
     */
    suspend fun restoreCe(): Boolean {
        val builder = DumlBuilder()
        val ce = byteArrayOf(68,69,0,0,68,69,0,0,1,0)
        val steps = listOf(
            DumlFrame(130,32,16,88,18,byteArrayOf(3,1,0)),
            DumlFrame(130,32,0,0,31,byteArrayOf(0,0,1)),
            DumlFrame(130,32,7,48,9,ce),
            DumlFrame(130,32,7,48,9,ce),
            DumlFrame(130,32,16,88,18,byteArrayOf(3,1,0))
        )
        var any = false
        repeat(2) { round ->
            for (frame in steps) {
                if (link.writeCeFrame(builder.buildFrame(frame))) any = true
                pause(30)
            }
            if (round == 0) pause(200)
        }
        return any
    }
}
