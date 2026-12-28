package com.freefcc.app

import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.IOException

/**
 * Reads the radio's actual link mode from the controller's wireless-link
 * service instead of inferring it from whether a socket write succeeded.
 *
 * The service listens on an abstract Unix datagram endpoint
 * ([SERVICE_ABSTRACT]). We bind a throwaway abstract endpoint of our own,
 * send a fixed 24-byte query and read the reply. Byte 24 of a valid reply is
 * the link mode:
 *
 * - `0` — SDR only (no cellular link)
 * - `1` — transitioning
 * - `3` — HYBRID (cellular link up)
 *
 * Anything else, a timeout, or a reply that fails the magic-byte check is
 * reported as [LinkMode.UNKNOWN] — never guessed.
 *
 * This is best-effort: some firmware builds do not expose the endpoint to
 * third-party apps, in which case every probe returns [LinkMode.UNKNOWN] and
 * callers fall back to unverified reporting.
 */
object WlmProbe {

    /** Wireless-link service endpoint. */
    private const val SERVICE_ABSTRACT = "/duss/mb/0xe07"

    /** Local abstract names to bind from: only these are routed by the service. */
    private val BIND_PORTS = intArrayOf(7681, 7682, 7683, 7684, 7685, 7690)

    /** How long a single bind/response attempt may take. */
    private const val TIMEOUT_MS = 600

    enum class LinkMode { SDR, TRANSITIONAL, HYBRID, UNKNOWN }

    /**
     * Reads the current link mode. Blocks for at most
     * `BIND_PORTS.size * TIMEOUT_MS` (3.6 s) and returns on the first valid
     * reply.
     */
    fun read(): LinkMode {
        val raw = readRaw() ?: return LinkMode.UNKNOWN
        return when (raw) {
            0 -> LinkMode.SDR
            1 -> LinkMode.TRANSITIONAL
            3 -> LinkMode.HYBRID
            else -> LinkMode.UNKNOWN
        }
    }

    /** Returns the raw link-mode byte, or null when no valid reply was read. */
    fun readRaw(): Int? {
        for (port in BIND_PORTS) {
            val value = readOnce(port)
            if (value != null) return value
        }
        return null
    }

    private fun readOnce(port: Int): Int? {
        var socket: LocalSocket? = null
        return try {
            // The service answers on a datagram socket.
            socket = LocalSocket(LocalSocket.SOCKET_DGRAM)
            socket.bind(LocalSocketAddress("/duss/mb/0x${Integer.toHexString(port)}", LocalSocketAddress.Namespace.ABSTRACT))
            socket.connect(LocalSocketAddress(SERVICE_ABSTRACT, LocalSocketAddress.Namespace.ABSTRACT))
            socket.soTimeout = TIMEOUT_MS

            socket.outputStream.apply {
                write(query(port))
                flush()
            }

            // A valid reply is at least 25 bytes: the 24-byte echo plus the mode.
            val buffer = ByteArray(64)
            val read = socket.inputStream.read(buffer)
            parseReply(buffer, read)
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            // SecurityException / IllegalArgumentException on locked-down builds.
            null
        } finally {
            try { socket?.close() } catch (_: IOException) {}
        }
    }

    /**
     * Validates a raw reply of [read] bytes and returns the link-mode byte, or
     * null when the reply is too short or does not carry the expected magic.
     */
    internal fun parseReply(buffer: ByteArray, read: Int): Int? {
        if (read < 25) return null
        if ((buffer[0].toInt() and 0xFF) != 0x21) return null
        if ((buffer[1].toInt() and 0xFF) != 0x12) return null
        if ((buffer[16].toInt() and 0xFF) != 0x0A) return null
        if ((buffer[18].toInt() and 0xFF) != 0x51) return null
        return buffer[24].toInt() and 0xFF
    }

    /** The fixed 24-byte query, parameterised with the bound port. */
    internal fun query(port: Int): ByteArray = byteArrayOf(
        0x21, 0x12, 0xAD.toByte(), 0xDE.toByte(),
        0x00, 0x00, 0x07, 0x0E,
        (port and 0xFF).toByte(), ((port shr 8) and 0xFF).toByte(),
        0x00, 0x00, 0x34, 0x12, 0x40, 0x00, 0x0A, 0x00, 0x51, 0x00,
        0x00, 0x00, 0x00, 0x00
    )
}
