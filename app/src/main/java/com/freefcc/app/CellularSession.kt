package com.freefcc.app

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay

internal interface CellularLink {
    fun readMode(): WlmProbe.LinkMode
    fun readSetting(): String
    fun setSetting(value: String): Boolean
    fun write(frame: ByteArray): Boolean
}

/** Uses only the app's existing permissions. Never starts or stops controller services. */
internal class ControllerCellularLink(private val transport: DumlTransport) : CellularLink {
    private val setting = "dbg.wlm_link_ctrl"
    override fun readMode() = WlmProbe.read()
    override fun write(frame: ByteArray) = transport.writeCellular(frame)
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
    data class Result(val verified: Boolean, val mode: WlmProbe.LinkMode, val message: String)

    companion object {
        fun validSerial(value: String) = value.length == 20 && value.all { it in '0'..'9' || it in 'A'..'Z' }
    }

    suspend fun change(serial: String, enable: Boolean, requestOnly: Boolean = false): Result {
        if (!validSerial(serial)) return Result(false, WlmProbe.LinkMode.UNKNOWN, "Check the 20-character aircraft serial.")
        val before = link.readMode()
        fun stopped(reason: String) = Result(false, before, reason)
        if (before == WlmProbe.LinkMode.UNKNOWN || before == WlmProbe.LinkMode.TRANSITIONAL) {
            return stopped("Wait for a stable SDR or HYBRID reading, then retry. Nothing sent.")
        }
        if (enable && before == WlmProbe.LinkMode.HYBRID) return Result(true, before, "Already HYBRID. Nothing sent.")
        if (requestOnly) {
            holdFcc(true)
            return sendAndVerify(DumlBuilder(), serial, enable, requestOnly = true)
        }
        val initial = link.readSetting()
        if (!enable && before == WlmProbe.LinkMode.SDR && (initial.isEmpty() || initial == "0")) {
            holdFcc(false)
            return Result(true, before, "Already SDR. Session cleared. Verify the region before flight.")
        }
        if (initial != "0" && initial != "1") return stopped("Controller link setting unavailable. Nothing sent.")
        // Check write permission before touching the region. Never guess after a denied setting.
        if (!link.setSetting(initial)) return stopped("Controller denied link control. Nothing sent.")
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
                for (frame in steps) {
                    if (!link.write(builder.buildFrame(frame))) return stopped("4G setup interrupted. Region may have changed. Check the radio before flight.")
                    pause(30)
                }
                pause(if (round == 0) 200 else 2000)
            }
        }
        if (initial == "0" && !link.setSetting("1")) return stopped("Link control failed. Check the radio region before flight.")
        pause(2000)
        return sendAndVerify(builder, serial, enable, requestOnly = false)
    }

    private suspend fun sendAndVerify(
        builder: DumlBuilder, serial: String, enable: Boolean, requestOnly: Boolean
    ): Result {
        val payload = ByteArray(23)
        payload[2] = if (enable) 1 else 0
        serial.toByteArray(Charsets.US_ASCII).copyInto(payload, 3)
        val request = builder.buildFrame(DumlFrame(2, 0, 81, 26, 238, payload))
        val count = if (enable && !requestOnly) 3 else 1
        repeat(count) { index ->
            if (!link.write(request)) return Result(false, link.readMode(), "4G request interrupted. Check the link and region before flight.")
            if (index + 1 < count) pause(2010)
        }
        val target = if (enable) WlmProbe.LinkMode.HYBRID else WlmProbe.LinkMode.SDR
        var mode = WlmProbe.LinkMode.UNKNOWN
        for (attempt in 1..4) {
            pause(500)
            mode = link.readMode()
            if (mode == target) break
        }
        if (mode != target) return Result(false, mode, "4G change not confirmed. Check the link and radio region before flight.")
        if (!enable) {
            if (!requestOnly && !link.setSetting("0")) return Result(false, mode, "SDR confirmed but link control could not be cleared. Restart and recheck.")
            holdFcc(false)
        }
        if (requestOnly) return Result(true, mode, if (enable) "HYBRID reported. Internet access not verified."
            else "SDR reported. Bench session ended.")
        return Result(true, mode, if (enable) "HYBRID confirmed. Check signal and region before flight."
            else "SDR confirmed. Turning off 4G does not restore your previous region.")
    }
}
