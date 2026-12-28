package com.freefcc.app

import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

/**
 * A single DUML command frame, before wire-encoding.
 *
 * DUML is DJI's internal command protocol used over a local TCP proxy
 * (127.0.0.1:40009) on their controllers. Each frame is a self-contained
 * binary command with CRC checks.
 *
 * @property sender   Sender byte — low 5 bits = device type, high 3 bits = index
 * @property cmdType  Command type byte — bit 7 = packet type (0=Request, 1=Response),
 *                     bits 5-6 = ack type, bits 0-2 = encryption
 * @property cmdSet   Command set (groups of related commands — see CMD_SET_TYPE)
 * @property cmdId    Command ID within the set
 * @property dst      Destination byte — low 5 bits = device type, high 3 bits = index
 * @property payload  Raw payload bytes
 */
data class DumlFrame(
    val sender: Int,
    val cmdType: Int,
    val cmdSet: Int,
    val cmdId: Int,
    val dst: Int,
    val payload: ByteArray
)

/**
 * Builds wire-format DUML frames from structured input.
 *
 * Wire format (little-endian, 0x55 packet type):
 *   Byte  0       0x55 (magic)
 *   Byte  1-2     Length (bits 0-9) + version (bits 10-15), version is always 1
 *   Byte  3       CRC-8 of bytes 0-2 (polynomial 0x8C reflected, init 0x77)
 *   Byte  4       Sender (type + index)
 *   Byte  5       Receiver (type + index)
 *   Byte  6-7     Sequence number (LE)
 *   Byte  8       Command type (packet_type + ack_type + encrypt_type)
 *   Byte  9       Command set
 *   Byte  10      Command ID
 *   Byte  11..N   Payload
 *   Byte  N+1..N+2  CRC-16 of bytes 0..N (polynomial 0x8408 reflected of 0x1021, init 0x3692)
 *
 * Reference: https://github.com/o-gs/dji-firmware-tools/blob/master/comm_dat2pcap.py
 */
class DumlBuilder(initialSequence: Int? = null) {

    // One process-wide fetch-and-increment counter starting at 0x1000, shared
    // by every builder that does not pin its own start. This matches the DUML
    // sender convention used across the link (each frame consumes the next
    // sequence number regardless of which operation built it).
    private val sequenceNumber =
        if (initialSequence != null) AtomicInteger(initialSequence) else sharedSequence

    /** Builds a single DUML frame as a byte array, ready to send over TCP. */
    fun buildFrame(frame: DumlFrame): ByteArray {
        val payload = frame.payload
        val totalLength = payload.size + 13 // 11 header + payload + 2 CRC

        require(totalLength <= 1023) { "Frame too long: $totalLength bytes (max 1023)" }

        val out = ByteArray(totalLength)

        // Header
        out[0] = 0x55
        out[1] = (totalLength and 0xFF).toByte()
        out[2] = (((totalLength shr 8) and 0x03) or 0x04).toByte() // version=1 in bits 10-15
        out[3] = crc8(out, 0, 3).toByte()

        // Routing + command type
        out[4] = frame.sender.toByte()
        out[5] = frame.dst.toByte()
        val seq = sequenceNumber.getAndIncrement() and 0xFFFF
        out[6] = (seq and 0xFF).toByte()
        out[7] = ((seq shr 8) and 0xFF).toByte()
        out[8] = frame.cmdType.toByte()
        out[9] = frame.cmdSet.toByte()
        out[10] = frame.cmdId.toByte()

        // Payload
        System.arraycopy(payload, 0, out, 11, payload.size)

        // CRC-16
        val crc = crc16(out, 0, 11 + payload.size)
        out[totalLength - 2] = (crc and 0xFF).toByte()
        out[totalLength - 1] = ((crc shr 8) and 0xFF).toByte()

        return out
    }

    companion object {

        // One process-wide fetch-and-increment counter starting at 0x1000,
        // shared by every builder that does not pin its own start.
        internal val sharedSequence = AtomicInteger(0x1000)

        // CRC-8 table — polynomial 0x8C (reflected of 0x140), 256 entries
        private val CRC8_TABLE = intArrayOf(
            0x00,0x5E,0xBC,0xE2,0x61,0x3F,0xDD,0x83,0xC2,0x9C,0x7E,0x20,0xA3,0xFD,0x1F,0x41,
            0x9D,0xC3,0x21,0x7F,0xFC,0xA2,0x40,0x1E,0x5F,0x01,0xE3,0xBD,0x3E,0x60,0x82,0xDC,
            0x23,0x7D,0x9F,0xC1,0x42,0x1C,0xFE,0xA0,0xE1,0xBF,0x5D,0x03,0x80,0xDE,0x3C,0x62,
            0xBE,0xE0,0x02,0x5C,0xDF,0x81,0x63,0x3D,0x7C,0x22,0xC0,0x9E,0x1D,0x43,0xA1,0xFF,
            0x46,0x18,0xFA,0xA4,0x27,0x79,0x9B,0xC5,0x84,0xDA,0x38,0x66,0xE5,0xBB,0x59,0x07,
            0xDB,0x85,0x67,0x39,0xBA,0xE4,0x06,0x58,0x19,0x47,0xA5,0xFB,0x78,0x26,0xC4,0x9A,
            0x65,0x3B,0xD9,0x87,0x04,0x5A,0xB8,0xE6,0xA7,0xF9,0x1B,0x45,0xC6,0x98,0x7A,0x24,
            0xF8,0xA6,0x44,0x1A,0x99,0xC7,0x25,0x7B,0x3A,0x64,0x86,0xD8,0x5B,0x05,0xE7,0xB9,
            0x8C,0xD2,0x30,0x6E,0xED,0xB3,0x51,0x0F,0x4E,0x10,0xF2,0xAC,0x2F,0x71,0x93,0xCD,
            0x11,0x4F,0xAD,0xF3,0x70,0x2E,0xCC,0x92,0xD3,0x8D,0x6F,0x31,0xB2,0xEC,0x0E,0x50,
            0xAF,0xF1,0x13,0x4D,0xCE,0x90,0x72,0x2C,0x6D,0x33,0xD1,0x8F,0x0C,0x52,0xB0,0xEE,
            0x32,0x6C,0x8E,0xD0,0x53,0x0D,0xEF,0xB1,0xF0,0xAE,0x4C,0x12,0x91,0xCF,0x2D,0x73,
            0xCA,0x94,0x76,0x28,0xAB,0xF5,0x17,0x49,0x08,0x56,0xB4,0xEA,0x69,0x37,0xD5,0x8B,
            0x57,0x09,0xEB,0xB5,0x36,0x68,0x8A,0xD4,0x95,0xCB,0x29,0x77,0xF4,0xAA,0x48,0x16,
            0xE9,0xB7,0x55,0x0B,0x88,0xD6,0x34,0x6A,0x2B,0x75,0x97,0xC9,0x4A,0x14,0xF6,0xA8,
            0x74,0x2A,0xC8,0x96,0x15,0x4B,0xA9,0xF7,0xB6,0xE8,0x0A,0x54,0xD7,0x89,0x6B,0x35
        )

        // CRC-16 table — polynomial 0x8408 (reflected of 0x1021), 256 entries
        private val CRC16_TABLE = intArrayOf(
            0x0000,0x1189,0x2312,0x329B,0x4624,0x57AD,0x6536,0x74BF,0x8C48,0x9DC1,0xAF5A,0xBED3,0xCA6C,0xDBE5,0xE97E,0xF8F7,
            0x1081,0x0108,0x3393,0x221A,0x56A5,0x472C,0x75B7,0x643E,0x9CC9,0x8D40,0xBFDB,0xAE52,0xDAED,0xCB64,0xF9FF,0xE876,
            0x2102,0x308B,0x0210,0x1399,0x6726,0x76AF,0x4434,0x55BD,0xAD4A,0xBCC3,0x8E58,0x9FD1,0xEB6E,0xFAE7,0xC87C,0xD9F5,
            0x3183,0x200A,0x1291,0x0318,0x77A7,0x662E,0x54B5,0x453C,0xBDCB,0xAC42,0x9ED9,0x8F50,0xFBEF,0xEA66,0xD8FD,0xC974,
            0x4204,0x538D,0x6116,0x709F,0x0420,0x15A9,0x2732,0x36BB,0xCE4C,0xDFC5,0xED5E,0xFCD7,0x8868,0x99E1,0xAB7A,0xBAF3,
            0x5285,0x430C,0x7197,0x601E,0x14A1,0x0528,0x37B3,0x263A,0xDECD,0xCF44,0xFDDF,0xEC56,0x98E9,0x8960,0xBBFB,0xAA72,
            0x6306,0x728F,0x4014,0x519D,0x2522,0x34AB,0x0630,0x17B9,0xEF4E,0xFEC7,0xCC5C,0xDDD5,0xA96A,0xB8E3,0x8A78,0x9BF1,
            0x7387,0x620E,0x5095,0x411C,0x35A3,0x242A,0x16B1,0x0738,0xFFCF,0xEE46,0xDCDD,0xCD54,0xB9EB,0xA862,0x9AF9,0x8B70,
            0x8408,0x9581,0xA71A,0xB693,0xC22C,0xD3A5,0xE13E,0xF0B7,0x0840,0x19C9,0x2B52,0x3ADB,0x4E64,0x5FED,0x6D76,0x7CFF,
            0x9489,0x8500,0xB79B,0xA612,0xD2AD,0xC324,0xF1BF,0xE036,0x18C1,0x0948,0x3BD3,0x2A5A,0x5EE5,0x4F6C,0x7DF7,0x6C7E,
            0xA50A,0xB483,0x8618,0x9791,0xE32E,0xF2A7,0xC03C,0xD1B5,0x2942,0x38CB,0x0A50,0x1BD9,0x6F66,0x7EEF,0x4C74,0x5DFD,
            0xB58B,0xA402,0x9699,0x8710,0xF3AF,0xE226,0xD0BD,0xC134,0x39C3,0x284A,0x1AD1,0x0B58,0x7FE7,0x6E6E,0x5CF5,0x4D7C,
            0xC60C,0xD785,0xE51E,0xF497,0x8028,0x91A1,0xA33A,0xB2B3,0x4A44,0x5BCD,0x6956,0x78DF,0x0C60,0x1DE9,0x2F72,0x3EFB,
            0xD68D,0xC704,0xF59F,0xE416,0x90A9,0x8120,0xB3BB,0xA232,0x5AC5,0x4B4C,0x79D7,0x685E,0x1CE1,0x0D68,0x3FF3,0x2E7A,
            0xE70E,0xF687,0xC41C,0xD595,0xA12A,0xB0A3,0x8238,0x93B1,0x6B46,0x7ACF,0x4854,0x59DD,0x2D62,0x3CEB,0x0E70,0x1FF9,
            0xF78F,0xE606,0xD49D,0xC514,0xB1AB,0xA022,0x92B9,0x8330,0x7BC7,0x6A4E,0x58D5,0x495C,0x3DE3,0x2C6A,0x1EF1,0x0F78
        )

        fun crc8(data: ByteArray, offset: Int, length: Int): Int {
            var c = 0x77
            for (i in offset until offset + length) {
                c = CRC8_TABLE[(c xor data[i].toInt()) and 0xFF]
            }
            return c and 0xFF
        }

        fun crc16(data: ByteArray, offset: Int, length: Int): Int {
            var c = 0x3692
            for (i in offset until offset + length) {
                c = CRC16_TABLE[(c xor data[i].toInt()) and 0xFF] xor (c shr 8)
            }
            return c and 0xFFFF
        }

        /** Length of one complete DUML frame, or zero for noise, damage or truncation. */
        internal fun validFrameLength(data: ByteArray, offset: Int, requireVersion: Boolean = true): Int {
            if (data.size - offset < 13 || data[offset].toInt() != 0x55) return 0
            val header = data[offset + 2].toInt()
            if (requireVersion && header shr 2 != 1) return 0
            val len = (data[offset + 1].toInt() and 255) or ((header and 3) shl 8)
            if (len < 13 || len > data.size - offset) return 0
            if (crc8(data, offset, 3) != (data[offset + 3].toInt() and 255)) return 0
            val end = offset + len
            val expected = (data[end - 2].toInt() and 255) or ((data[end - 1].toInt() and 255) shl 8)
            return if (crc16(data, offset, len - 2) == expected) len else 0
        }

        /**
         * Validates a raw response frame against the request it should answer.
         *
         * Checks magic, encoded length (must exactly match the byte count received —
         * catches truncated/appended reads), header CRC-8, full-frame CRC-16, the
         * response bit in cmdType, matching sequence number, reversed sender/receiver
         * routing, and matching command set/ID. Pure function, no I/O — every check
         * runs against the two byte arrays given.
         *
         * Wire layout used here:
         *   [4] sender, [5] dst, [6-7] seq, [8] cmdType, [9] cmdSet, [10] cmdId
         * A response echoes [4]<->[5] (sender<->receiver reversed) and sets
         * bit 7 of [8] (cmdType response flag).
         *
         * @return the response payload on success, or null on any mismatch
         */
        fun validateResponse(request: ByteArray, response: ByteArray): ByteArray? {
            val totalLength = validFrameLength(response, 0)
            if (totalLength == 0 || totalLength != response.size) return null

            if (request.size < 11) return null

            val cmdType = response[8].toInt() and 0xFF
            if ((cmdType and 0x80) == 0) return null // response bit not set

            if (response[6] != request[6] || response[7] != request[7]) return null // sequence
            if (response[4] != request[5] || response[5] != request[4]) return null // reversed routing
            if (response[9] != request[9] || response[10] != request[10]) return null // cmd set/id

            val payloadLength = totalLength - 13
            if (payloadLength <= 0) return ByteArray(0)
            return response.copyOfRange(11, 11 + payloadLength)
        }

        /**
         * Scans [data] (everything the proxy returned after a write, which may
         * include unrelated telemetry broadcast on the same socket) for the
         * response that answers [request], and returns its payload.
         *
         * Every 0x55 byte is tried as a frame start; a candidate is accepted
         * only if [validateResponse] passes (CRCs, sequence, routing, cmd).
         *
         * @return the matching response payload, or null if none was found
         */
        fun findResponse(request: ByteArray, data: ByteArray, discovery: Boolean = false): ByteArray? {
            var i = 0
            while (i + 13 <= data.size) {
                if (data[i] == 0x55.toByte()) {
                    val len = (data[i + 1].toInt() and 0xFF) or ((data[i + 2].toInt() and 0x03) shl 8)
                    if (len >= 13 && i + len <= data.size && validFrameLength(data, i) == len) {
                        val frame = data.copyOfRange(i, i + len)
                        // A route-table response is accepted by its command, not by
                        // its sequence or addressing: the link reports the current
                        // table from whichever component index it is using.
                        if (discovery && isRouteTableResponse(frame)) {
                            val table = frame.copyOfRange(11, len - 2)
                            if (FccRouting.hasRoutes(table)) return table
                        }
                        // Only a route inquiry can be answered from an as-yet unknown index.
                        val sender = data[i + 4]
                        val expected = if (discovery && request.size >= 13 &&
                            request[9].toInt() == 0 && request[10] == 0xb8.toByte() &&
                            (sender.toInt() and 31) == request[5].toInt() && sender != request[5]
                        ) request.clone().apply { this[5] = sender } else request
                        val payload = validateResponse(expected, frame)
                        // An error or empty table can precede a usable reply on the same link.
                        if (payload != null && (!discovery || FccRouting.hasRoutes(payload))) return payload
                    }
                }
                i++
            }
            return null
        }

        internal fun isRouteTableResponse(frame: ByteArray): Boolean =
            (frame[8].toInt() and 0x80) != 0 && frame[9].toInt() == 0 && frame[10] == 0xb8.toByte()

        /**
         * Classifies what came back for one written frame.
         *
         * DJI responses carry a result code in the first payload byte
         * (0x00 = success, anything else = rejected/failed). An empty-payload
         * response counts as OK with no code.
         */
        fun classifyAck(request: ByteArray, written: Boolean, data: ByteArray): AckResult {
            if (!written) return AckResult(AckStatus.WRITE_FAILED, null, ByteArray(0))
            if (data.isEmpty()) return AckResult(AckStatus.NO_REPLY, null, ByteArray(0))
            val payload = findResponse(request, data)
                ?: return AckResult(AckStatus.UNMATCHED, null, data.copyOf(minOf(data.size, 64)))
            if (payload.isEmpty()) return AckResult(AckStatus.ACK_OK, null, payload)
            val ret = payload[0].toInt() and 0xFF
            return AckResult(if (ret == 0) AckStatus.ACK_OK else AckStatus.ACK_ERROR, ret, payload)
        }
    }
}

/** What the proxy returned for one written frame. */
enum class AckStatus {
    /** Matching response with result code 0x00 (or no payload). */
    ACK_OK,
    /** Matching response with a non-zero result code — the target rejected the command. */
    ACK_ERROR,
    /** Bytes came back but none of them is a valid response to this frame. */
    UNMATCHED,
    /** Nothing came back within the read window. */
    NO_REPLY,
    /** The TCP connect/write itself failed. */
    WRITE_FAILED
}

/**
 * @property retCode  result code (first response payload byte), null if not applicable
 * @property bytes    the response payload for ACK_OK/ACK_ERROR, or the first
 *                    raw bytes read for UNMATCHED (so testers can still report them)
 */
class AckResult(val status: AckStatus, val retCode: Int?, val bytes: ByteArray)

/** One written frame plus what came back for it. */
data class FrameAck(
    val round: Int,
    val index: Int,
    val cmdSet: Int,
    val cmdId: Int,
    val dst: Int,
    val status: AckStatus,
    val retCode: Int?,
    val bytes: ByteArray
)

/** Result of [DumlTransport.sendFramesDetailed]. */
data class SendReport(val allWritesOk: Boolean, val acks: List<FrameAck>) {
    /** True when at least one frame write succeeded (the command was sent). */
    val anyWriteOk: Boolean get() = acks.any { it.status != AckStatus.WRITE_FAILED }

    fun count(status: AckStatus) = acks.count { it.status == status }

    /** One-line summary, e.g. "ACKs: 38 ok, 2 rejected, 0 unmatched, 2 no reply (of 42)". */
    fun summary(): String =
        "ACKs: ${count(AckStatus.ACK_OK)} ok, ${count(AckStatus.ACK_ERROR)} rejected, " +
        "${count(AckStatus.UNMATCHED)} unmatched, ${count(AckStatus.NO_REPLY)} no reply" +
        (if (count(AckStatus.WRITE_FAILED) > 0) ", ${count(AckStatus.WRITE_FAILED)} write failed" else "") +
        " (of ${acks.size})"
}

/**
 * Sends DUML frames to the controller's local TCP proxy at 127.0.0.1:40009.
 *
 * One frame is sent per TCP connection: open, write, read the reply, close.
 */
class DumlTransport {

    // Ports that DJI controllers may listen on for DUML commands.
    // RC2 uses 40009. RC Pro 2 and RC Plus use 40007 or 8901-8904.
    private val SCAN_PORTS = listOf(PORT, PORT_LED, PORT_ALT_1, PORT_ALT_2, PORT_ALT_3, PORT_ALT_4)

    /**
     * Finds which port the DUML proxy is listening on by trying each one.
     * Caches the result so subsequent calls don't need to scan.
     */
    private var discoveredPort: Int = -1

    /**
     * Serialises every connection to the local DUML proxy. The proxy is
     * sensitive to concurrent clients: a passive route listener must never
     * hold a connection while a query or a frame send is in flight.
     */
    private val proxyLock = Any()

    /** Returns the port that was detected, or -1 if none found yet. */
    fun getDetectedPort(): Int = discoveredPort

    private fun findWorkingPort(): Int {
        // The port is detected at connect; probing it before every connection
        // would open an empty client and can starve the real one.
        if (discoveredPort > 0) return discoveredPort
        for (p in SCAN_PORTS) {
            if (isReachable(p)) {
                discoveredPort = p
                return p
            }
        }
        return PORT // fallback to default
    }

    /**
     * Sends a list of frames over multiple rounds, discarding ACKs.
     * Automatically finds the correct DUML port for the controller type.
     *
     * Uses pipelined short-lived TCP connections (one frame per connection,
     * matching the DJI proxy contract) with aggressive ACK handling: the ACK
     * read uses the shortest timeout that still reliably drains the proxy
     * response, and the post-ACK settle delay is minimal. This gives a fast
     * apply (e.g. a 21-frame, 2-round FCC switch completes in a few seconds on a healthy
     * RC link, vs ~12s with the old generous timeouts).
     *
     * @param onProgress Called with a 0..1 float as frames are sent
     * @return true only if every frame write succeeded (false for an empty list)
     */
    fun sendFrames(
        frames: List<ByteArray>,
        rounds: Int = 1,
        interFrameDelayMs: Long = 150,
        interRoundDelayMs: Long = 0,
        readWindowMs: Int = 80,
        port: Int = PORT,
        routeFrames: Boolean = false,
        onProgress: (Float) -> Unit = {}
    ): Boolean {
        if (frames.isEmpty()) return false
        return sendFramesDetailed(
            frames, rounds, interFrameDelayMs, interRoundDelayMs, readWindowMs, port,
            waitForAck = false, datagram = false, routeFrames = routeFrames, onProgress = onProgress
        ).allWritesOk
    }

    /**
     * Same as [sendFrames], but keeps what the proxy returned for every frame
     * and classifies it (see [DumlBuilder.classifyAck]).
     *
     * With [waitForAck] = false the timing is identical to [sendFrames] (one
     * short read per frame), so this can back the normal apply. With
     * [waitForAck] = true it keeps reading for up to [readWindowMs] until the
     * matching response arrives — slower, used by the diagnostic.
     *
     * Note: a write that succeeds is NOT proof the aircraft applied anything.
     * The ACK status is the closest signal available here.
     */
    fun sendFramesDetailed(
        frames: List<ByteArray>,
        rounds: Int = 1,
        interFrameDelayMs: Long = 150,
        interRoundDelayMs: Long = 0,
        readWindowMs: Int = 80,
        port: Int = PORT,
        waitForAck: Boolean = false,
        datagram: Boolean = false,
        routeFrames: Boolean = false,
        onProgress: (Float) -> Unit = {}
    ): SendReport = synchronized(proxyLock) {
        sendFramesDetailedLocked(
            frames, rounds, interFrameDelayMs, interRoundDelayMs, readWindowMs, port,
            waitForAck, datagram, routeFrames, onProgress
        )
    }

    private fun sendFramesDetailedLocked(
        frames: List<ByteArray>,
        rounds: Int,
        interFrameDelayMs: Long,
        interRoundDelayMs: Long,
        readWindowMs: Int,
        port: Int,
        waitForAck: Boolean,
        datagram: Boolean,
        routeFrames: Boolean,
        onProgress: (Float) -> Unit
    ): SendReport {
        if (frames.isEmpty()) return SendReport(false, emptyList())

        // If port is the default (40009), scan for the actual working port.
        // If port is explicitly set (e.g. 40007 for LED), use it directly.
        val effectivePort = if (!datagram && port == PORT) findWorkingPort() else port

        // Resolve the route table once for the whole apply, then send the same
        // ordered batch in every round (a later observation does not rewrite
        // frames that were already built for this operation).
        val outgoing = if (routeFrames) frames.map { routeFrame(it) } else frames

        // Attempt every frame regardless of earlier failures, but only report
        // success if every single write succeeded — a partial send is a failed
        // apply, not a success.
        val results = mutableListOf<Boolean>()
        val acks = mutableListOf<FrameAck>()
        val totalSends = outgoing.size * rounds
        var sent = 0

        for (round in 0 until rounds) {
            outgoing.forEachIndexed { index, outFrame ->
                val (written, data) = if (datagram) {
                    sendDatagram(outFrame, if (waitForAck) readWindowMs else 0)
                } else {
                    sendOneFrameCapture(outFrame, readWindowMs, effectivePort, waitForAck)
                }
                results.add(written)
                val ack = DumlBuilder.classifyAck(outFrame, written, data)
                acks.add(
                    FrameAck(
                        round = round,
                        index = index,
                        cmdSet = byteAt(outFrame, 9),
                        cmdId = byteAt(outFrame, 10),
                        dst = byteAt(outFrame, 5),
                        status = ack.status,
                        retCode = ack.retCode,
                        bytes = ack.bytes
                    )
                )
                sent++
                onProgress(sent.toFloat() / totalSends)
                if (interFrameDelayMs > 0) Thread.sleep(interFrameDelayMs)
            }
            if (interRoundDelayMs > 0 && round < rounds - 1) {
                Thread.sleep(interRoundDelayMs)
            }
        }
        return SendReport(allFramesSucceeded(results), acks)
    }

    /**
     * Sends a single frame and returns the raw response payload.
     * Used for request/response commands like version inquiry.
     *
     * The proxy interleaves unrelated telemetry with the answer, so this
     * scans everything received in the window for the frame that actually
     * answers [frame] (see [sendAndAwaitResponse]) and returns its payload.
     *
     * @return response payload, or null if no response was received
     */
    fun sendAndReceive(frame: ByteArray, readWindowMs: Int = 500, port: Int = PORT): ByteArray? =
        sendAndAwaitResponse(frame, readWindowMs, port)

    /**
     * Reads the radio's configured region/country code.
     *
     * Sends the Wi-Fi country-code query (`07:19`) to the aircraft-side radio
     * and parses the reply payload for a 2–8 letter code such as `AU` or `DE`.
     * Two payload variants are tried because the query accepts an optional
     * band selector; whichever answers first wins.
     *
     * @return the region code, or null if the radio did not answer usefully
     */
    fun readRegion(readWindowMs: Int = 350, routing: FccRouting = FccRouting.legacy): String? {
        val builder = DumlBuilder()
        for (payload in listOf(ByteArray(0), byteArrayOf(0xC0.toByte()))) {
            val frame = try {
                builder.buildFrame(
                    DumlFrame(sender = 130, cmdType = 32, cmdSet = 7, cmdId = 0x19, dst = 9, payload = payload)
                )
            } catch (_: IllegalArgumentException) {
                continue
            }
            val reply = queryRadio(frame, readWindowMs, routing) ?: continue
            ApplyPolicy.parseRegionCode(reply)?.let { return it }
        }
        return null
    }

    /**
     * Writes [frame] and keeps reading until the response that answers it
     * arrives or [windowMs] elapses.
     *
     * The proxy also streams unrelated telemetry on the same connection, so
     * the first frame read back is often not the answer. [sendAndReceive]
     * only looks at that first frame; this scans everything received with
     * [DumlBuilder.findResponse] (CRC, sequence, routing and command checks).
     *
     * @return the validated response payload, or null if none arrived
     */
    internal fun sendAndAwaitResponse(
        frame: ByteArray, windowMs: Int = 500, port: Int = PORT, observations: FccRouting.Observations? = null
    ): ByteArray? = synchronized(proxyLock) {
        sendAndAwaitResponseLocked(frame, windowMs, port, observations)
    }

    private fun sendAndAwaitResponseLocked(
        frame: ByteArray, windowMs: Int, port: Int, observations: FccRouting.Observations?
    ): ByteArray? {
        var socket: Socket? = null
        try {
            val effectivePort = if (port == PORT) findWorkingPort() else port
            val outFrame = routeFrame(frame)
            socket = Socket()
            socket.connect(InetSocketAddress(HOST, effectivePort), CONNECT_TIMEOUT_MS)
            socket.tcpNoDelay = true
            socket.soTimeout = 60
            socket.getOutputStream().apply { write(outFrame); flush() }
            val input = socket.getInputStream()
            val acc = ByteArrayOutputStream()
            val buf = ByteArray(2048)
            val deadline = System.nanoTime() + windowMs * 1_000_000L
            while (System.nanoTime() < deadline && acc.size() < 65536) {
                try {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n > 0) {
                        acc.write(buf, 0, n)
                        val bytes = acc.toByteArray()
                        learnedRoutes.record(bytes)
                        DumlBuilder.findResponse(outFrame, bytes, discovery = observations != null)?.let {
                            observations?.record(bytes)
                            return it
                        }
                    }
                } catch (_: java.net.SocketTimeoutException) { /* read timeout — keep waiting */ }
                  catch (_: IOException) { break /* connection reset — stop reading */ }
            }
            if (acc.size() > 0) {
                val bytes = acc.toByteArray()
                learnedRoutes.record(bytes)
                observations?.record(bytes)
            }
            return null
        } catch (_: IOException) {
            return null
        } finally {
            try { socket?.close() } catch (_: IOException) {}
        }
    }

    /**
     * Probes for the aircraft serial number.
     *
     * Strategy (most reliable first):
     * 1. Passive listen on the DUML proxy for telemetry matching the full
     *    1581XXXXXXXXXXX aircraft serial (16-20 chars). This is the real
     *    factory serial printed on the airframe.
     * 2. If no full serial appears, also accept the short model-code pattern
     *    W[AM]xxx (5-6 chars: WA341, WM630, etc.). The short form is what the
     *    4G activation frames actually carry (see captured profiles), but the
     *    full form is preferred for display and any 4G payload that wants it.
     *
     * The probe is passive: no DUML command is sent. The controller's proxy
     * emits unsolicited status broadcasts containing the drone serial in
     * ASCII roughly once per second when the aircraft is linked and powered.
     *
     * The result is validated for 4G use: a 6-char W[AM]xxx model code is
     * accepted only as a fallback, since the 4G payload format expects at
     * least the model code. Callers that need the full 1581... serial should
     * check the length of the returned string.
     *
     * @param timeoutMs how long to listen for broadcasts (default 1500ms)
     * @return the serial string (empty if nothing matched within the window)
     */
    fun probeSerial(timeoutMs: Int = 1500): String {
        // Passive telemetry: accumulate raw bytes and extract the serial,
        // including serials carried inside 55 CC 30 75 length-prefixed chunks
        // (some firmware wraps the serial that way, so a plain regex misses it).
        val passive = listenAndExtract(timeoutMs)
        if (passive.isNotEmpty()) return passive

        // Fallback: the short W[AM]xxx model code (some links only broadcast this).
        return listenForSerial(Regex("W[AM][0-9]{3}"), minOf(timeoutMs, 1000))
    }

    // --- Serial detection: passive extraction + active query ---

    /** Serial-query targets: aircraft flight controller (3), remote radio (6). */
    private val serialQueryTargets = listOf(3, 6)
    /** Version/serial inquiry command IDs in the GENERAL (cmdSet 0) set. */
    private val serialQueryCmdIds = listOf(87, 1)
    private val serialQueryBuilder = DumlBuilder()

    /**
     * Passively listens for telemetry and extracts the aircraft serial,
     * reassembling 55 CC 30 75 length-prefixed chunks when present.
     */
    private fun listenAndExtract(timeoutMs: Int): String {
        var socket: Socket? = null
        try {
            val port = findWorkingPort()
            socket = Socket()
            socket.connect(InetSocketAddress(HOST, port), CONNECT_TIMEOUT_MS)
            socket.soTimeout = 200
            val input = socket.getInputStream()
            val acc = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline && acc.size() < 524288) {
                try {
                    val n = input.read(buf)
                    if (n > 0) {
                        acc.write(buf, 0, n)
                        learnedRoutes.record(acc.toByteArray())
                        val s = SerialParser.extract(acc.toByteArray(), final = false)
                        if (s.isNotEmpty()) return s
                    } else if (n < 0) break
                } catch (_: IOException) { /* read timeout — keep listening */ }
            }
            // Window closed: settle on the best candidate seen so far.
            return SerialParser.extract(acc.toByteArray(), final = true)
        } catch (_: IOException) { /* connection failed */ }
        finally { try { socket?.close() } catch (_: IOException) {} }
        return ""
    }

    /**
     * Actively asks the aircraft (then the controller radio) for its serial by
     * sending a version/serial inquiry and reading the reply. Used when passive
     * telemetry does not surface the serial (the most common field failure).
     */
    fun probeSerialActive(perQueryMs: Int = 800): String {
        val port = findWorkingPort()
        for (dst in serialQueryTargets) {
            for (cmdId in serialQueryCmdIds) {
                val frame = serialQueryBuilder.buildFrame(
                    DumlFrame(sender = 42, cmdType = 0x40, cmdSet = 0, cmdId = cmdId, dst = dst, payload = ByteArray(0))
                )
                val raw = sendAndReadRaw(routeFrame(frame), perQueryMs, port)
                if (raw.isEmpty()) continue
                val fromFrame = SerialParser.parseQueryResponse(raw, cmdId)
                if (fromFrame.isNotEmpty()) return fromFrame
                val fromScan = SerialParser.extract(raw, final = true)
                if (fromScan.isNotEmpty()) return fromScan
            }
        }
        return ""
    }

    /** Writes a frame then reads whatever the proxy returns within the window. */
    private fun sendAndReadRaw(frame: ByteArray, windowMs: Int, port: Int): ByteArray {
        var socket: Socket? = null
        return try {
            socket = Socket()
            socket.connect(InetSocketAddress(HOST, port), CONNECT_TIMEOUT_MS)
            socket.tcpNoDelay = true
            socket.soTimeout = 120
            socket.getOutputStream().apply { write(frame); flush() }
            val input = socket.getInputStream()
            val acc = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            val deadline = System.currentTimeMillis() + windowMs
            while (System.currentTimeMillis() < deadline && acc.size() < 65536) {
                try {
                    val n = input.read(buf)
                    if (n > 0) {
                        acc.write(buf, 0, n)
                        learnedRoutes.record(acc.toByteArray())
                    } else if (n < 0) break
                } catch (_: IOException) { /* keep reading until the window closes */ }
            }
            acc.toByteArray()
        } catch (_: IOException) { ByteArray(0) }
        finally { try { socket?.close() } catch (_: IOException) {} }
    }

    /**
     * Opens a TCP socket to the DUML proxy and listens for data
     * matching the given regex pattern.
     */
    private fun listenForSerial(pattern: Regex, timeoutMs: Int): String {
        var socket: Socket? = null
        try {
            val port = findWorkingPort()
            socket = Socket()
            socket.connect(InetSocketAddress(HOST, port), CONNECT_TIMEOUT_MS)
            socket.soTimeout = 200

            val buffer = StringBuilder()
            val buf = ByteArray(4096)
            val input = socket.getInputStream()
            val deadline = System.currentTimeMillis() + timeoutMs

            while (System.currentTimeMillis() < deadline) {
                try {
                    val n = input.read(buf)
                    if (n > 0) {
                        learnedRoutes.record(buf.copyOf(n))
                        // Use ISO-8859-1 for 1:1 byte-to-char mapping — DUML
                        // telemetry is binary and UTF-8 decoding corrupts
                        // byte sequences that look like multi-byte chars.
                        buffer.append(String(buf, 0, n, Charsets.ISO_8859_1))
                        pattern.find(buffer.toString())?.let { return it.value }
                    }
                } catch (_: IOException) { /* read timeout — keep trying */ }
            }
        } catch (_: IOException) { /* connection failed */ }
        finally { try { socket?.close() } catch (_: IOException) {} }
        return ""
    }

    /**
     * Connects to the DUML proxy by scanning all known ports.
     * Caches the working port for subsequent calls.
     * Returns true if any port is reachable.
     */
    fun connect(): Boolean {
        for (p in SCAN_PORTS) {
            if (isReachable(p)) {
                discoveredPort = p
                return true
            }
        }
        discoveredPort = -1
        return false
    }

    /** Checks if the DUML proxy is reachable (controller is powered on). */
    fun isReachable(port: Int = PORT): Boolean {
        var socket: Socket? = null
        return try {
            socket = Socket()
            socket.connect(InetSocketAddress(HOST, port), CONNECT_TIMEOUT_MS)
            true
        } catch (_: IOException) { false }
        finally { try { socket?.close() } catch (_: IOException) {} }
    }

    /**
     * Listens for telemetry without sending anything and teaches the live
     * route table from every valid frame seen. Mirrors a connected receiver:
     * components advertise their indexed addresses in periodic traffic, so a
     * short listen fills routes before an apply even when no route-table reply
     * was received.
     */
    fun learnPassively(durationMs: Int = 1200) {
        if (durationMs <= 0) return
        // The connected controller link is the local TCP proxy; listen there
        // first, and only fall back to the wireless router if it is unreachable.
        if (listenTcpPassive(durationMs)) return
        try {
            LocalSocket(LocalSocket.SOCKET_DGRAM).use { socket ->
                connectRouter(socket, receive = true)
                val buf = ByteArray(8192)
                val deadline = System.currentTimeMillis() + durationMs
                while (System.currentTimeMillis() < deadline) {
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0) break
                    val n = try {
                        socket.soTimeout = remaining.toInt().coerceAtLeast(1)
                        socket.inputStream.read(buf)
                    } catch (_: java.net.SocketTimeoutException) {
                        break
                    } catch (_: IOException) {
                        break
                    }
                    if (n <= 0) break
                    learnedRoutes.record(buf.copyOf(n))
                }
            }
        } catch (_: IOException) {
        } catch (_: SecurityException) {
        }
    }

    /**
     * Holds one read-only connection to the local DUML proxy and teaches the
     * route table from everything received until [isActive] returns false.
     * Mirrors the controller link's background receive loop; never writes.
     */
    fun listenContinuously(isActive: () -> Boolean) {
        // Short, lock-scoped passive reads: the proxy is released between
        // slices so a query or frame send never waits behind the listener.
        while (isActive()) {
            val connected = listenTcpPassive(400)
            try {
                Thread.sleep(if (connected) 60 else 250)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            }
        }
    }

    /**
     * Reads telemetry from the local TCP proxy for [timeoutMs] without sending
     * anything and teaches the live route table. Returns false when the proxy
     * could not be opened.
     */
    fun listenTcpPassive(timeoutMs: Int = 600, port: Int = 0): Boolean = synchronized(proxyLock) {
        listenTcpPassiveLocked(timeoutMs, port)
    }

    private fun listenTcpPassiveLocked(timeoutMs: Int, port: Int): Boolean {
        var socket: Socket? = null
        return try {
            val effectivePort = if (port > 0) port else findWorkingPort()
            socket = Socket()
            socket.connect(InetSocketAddress(HOST, effectivePort), CONNECT_TIMEOUT_MS)
            socket.soTimeout = 200
            val input = socket.getInputStream()
            val buf = ByteArray(4096)
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val n = try {
                    input.read(buf)
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                } catch (_: IOException) {
                    break
                }
                if (n <= 0) break
                learnedRoutes.record(buf.copyOf(n))
            }
            true
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        } finally {
            try { socket?.close() } catch (_: IOException) {}
        }
    }

    /**
     * The wireless-link router accepts a connected stream for frame relay,
     * so this checks a real connection instead of an always-successful
     * datagram connect. A reachable router does not prove a cellular link
     * is active.
     */
    fun isRouterReachable(): Boolean {
        var socket: LocalSocket? = null
        return try {
            socket = LocalSocket(LocalSocket.SOCKET_STREAM)
            socket.connect(LocalSocketAddress(WLM_ABSTRACT, LocalSocketAddress.Namespace.ABSTRACT))
            true
        } catch (_: IOException) {
            false
        } catch (_: Throwable) {
            false
        } finally {
            try { socket?.close() } catch (_: IOException) {}
        }
    }

    internal fun queryRadio(frame: ByteArray, windowMs: Int, routing: FccRouting): ByteArray? {
        val outFrame = routeFrame(frame)
        if (routing.datagram) {
            val (_, data) = sendDatagram(outFrame, windowMs)
            DumlBuilder.findResponse(outFrame, data)?.let { return it }
        }
        return sendAndAwaitResponse(outFrame, windowMs)
    }

    /** Keep the legacy hold TCP-only. A wireless-only session needs actual routing evidence. */
    internal fun connectRadio(model: String, log: (String) -> Unit): Boolean =
        connect() || discoverFccRouting(model, log, wirelessOnly = true).wirelessOnly

    internal fun discoverFccRouting(
        model: String, log: (String) -> Unit, wirelessOnly: Boolean = false
    ): FccRouting {
        val builder = DumlBuilder()
        fun inquiry(dst: Int) = builder.buildFrame(DumlFrame(42, 64, 0, 0xb8, dst, EMPTY_BYTES))
        val requests = listOf(inquiry(3), inquiry(0))
        val wireless = FccRouting.Observations()
        try {
            discoverOverWlm(requests, wireless)?.let { reply ->
                log("Route table received over WLM")
                learnedRoutes.learnTable(reply)
                return wireless.result(model, viaWlm = true, reply)
            }
            log("WLM: no direct route reply")
        } catch (e: IOException) {
            log("WLM unavailable (${e.javaClass.simpleName})")
        } catch (_: SecurityException) {
            log("WLM restricted")
        } catch (_: RuntimeException) {
            log("WLM restricted")
        }
        val observed = wireless.result(model, viaWlm = true)
        if (wirelessOnly) return observed
        val tcp = FccRouting.Observations()
        for (dst in intArrayOf(3, 6, 0)) {
            val reply = sendAndAwaitResponse(routeFrame(inquiry(dst)), 1200, observations = tcp) ?: continue
            log("Route table received over TCP $discoveredPort from query to $dst")
            learnedRoutes.learnTable(reply)
            tcp.mergeFrom(wireless)
            return tcp.result(model, viaWlm = false, reply)
        }
        log("TCP $discoveredPort: no direct route reply")
        tcp.mergeFrom(wireless)
        return observed.preferStronger(tcp.result(model, viaWlm = false))
    }

    private fun connectRouter(socket: LocalSocket, receive: Boolean) {
        if (receive) {
            val name = "ofcc.discover.${android.os.Process.myPid()}.${System.nanoTime()}"
            socket.bind(LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT))
        }
        socket.connect(LocalSocketAddress(WLM_ABSTRACT, LocalSocketAddress.Namespace.ABSTRACT))
        socket.soTimeout = 150
    }

    /**
     * Route discovery over the wireless-link router. The router is a datagram
     * endpoint: bind a throwaway abstract name, connect, flush each query on
     * its own and read for up to 1200 ms with 150 ms idle slices. Every
     * received frame teaches the live route table; the first valid 0xB8
     * table payload is returned.
     */
    private fun discoverOverWlm(
        requests: List<ByteArray>, observations: FccRouting.Observations
    ): ByteArray? {
        var socket: LocalSocket? = null
        try {
            socket = LocalSocket(LocalSocket.SOCKET_DGRAM)
            try {
                val name = "ofcc.discover.${android.os.Process.myPid()}.${System.nanoTime()}"
                socket.bind(LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT))
            } catch (_: IOException) {
                // The router still answers an unbound sender; keep going.
            } catch (_: RuntimeException) {
            }
            socket.connect(LocalSocketAddress(WLM_ABSTRACT, LocalSocketAddress.Namespace.ABSTRACT))
            socket.soTimeout = 150
            val out = socket.outputStream
            for (request in requests) {
                try {
                    out.write(routeFrame(request))
                    out.flush()
                } catch (_: IOException) {
                    // A failed write must not stop the read window.
                }
            }
            val input = socket.inputStream
            val acc = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            val deadline = System.currentTimeMillis() + DISCOVERY_WINDOW_MS
            while (System.currentTimeMillis() < deadline && acc.size() < 262144) {
                val n = try {
                    input.read(buf)
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                } catch (_: IOException) {
                    // Some Android builds surface a datagram receive timeout as
                    // a plain IOException. Idle is not fatal inside the window.
                    continue
                }
                if (n < 0) break
                if (n == 0) continue
                acc.write(buf, 0, n)
                val bytes = acc.toByteArray()
                observations.record(bytes)
                learnedRoutes.record(bytes)
                scanRouteTable(bytes)?.let { return it }
            }
            return null
        } finally {
            try { socket?.close() } catch (_: IOException) {}
        }
    }

    /** Returns the route table payload if [data] contains a valid 0xB8 response with routes. */
    internal fun scanRouteTable(data: ByteArray): ByteArray? {
        var pos = 0
        while (pos + 13 <= data.size) {
            // The link's own parser checks magic, length and both CRCs but
            // not the version bits, so accept any version here as well.
            val length = DumlBuilder.validFrameLength(data, pos, requireVersion = false)
            if (length == 0) {
                pos++
                continue
            }
            val frame = data.copyOfRange(pos, pos + length)
            if (DumlBuilder.isRouteTableResponse(frame)) {
                val payload = frame.copyOfRange(11, length - 2)
                if (FccRouting.hasRoutes(payload)) return payload
            }
            pos += length
        }
        return null
    }

    internal fun writeCellular(frame: ByteArray): Boolean = sendDatagram(routeFrame(frame), 0).first

    /**
     * Writes one frame as an unbound datagram to the wireless-link router and
     * closes the socket. Used for the CE region restore block.
     */
    internal fun writeWlmDatagram(frame: ByteArray): Boolean = try {
        LocalSocket(LocalSocket.SOCKET_DGRAM).use { socket ->
            connectRouter(socket, receive = false)
            socket.outputStream.apply {
                write(routeFrame(frame))
                flush()
            }
            true
        }
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

    /** Opens the local DUML proxy, writes one frame and closes it. */
    internal fun writeTcpOnce(frame: ByteArray): Boolean = try {
        val port = findWorkingPort()
        Socket().use { socket ->
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(HOST, port), CONNECT_TIMEOUT_MS)
            socket.getOutputStream().apply {
                write(routeFrame(frame))
                flush()
            }
            true
        }
    } catch (_: IOException) {
        false
    }

    /**
     * Writes one frame over the wireless-link router. The router is a stream
     * endpoint: open a connection to its abstract name, write the frame and
     * close. Discovery, the link-mode probe and the CE restore use their own
     * datagram sockets; this is the frame relay path only.
     */
    private fun sendDatagram(frame: ByteArray, windowMs: Int): Pair<Boolean, ByteArray> {
        return try {
            LocalSocket(LocalSocket.SOCKET_STREAM).use { socket ->
                connectRouter(socket, receive = false)
                socket.outputStream.write(frame)
                true to if (windowMs > 0) receiveDatagrams(socket, listOf(frame), windowMs) else EMPTY_BYTES
            }
        } catch (_: IOException) {
            false to EMPTY_BYTES
        } catch (_: SecurityException) {
            false to EMPTY_BYTES
        }
    }

    /**
     * Applies the live learned route index to a target address that has no
     * index bits set (0..31) and fixes the frame CRC. An address that already
     * carries an index, or one with no learned route, is returned unchanged.
     */
    internal fun routeFrame(frame: ByteArray): ByteArray {
        // LED frames carry an 8-byte 55 CC 30 75 length prefix around the DUML
        // frame; route the inner frame and keep the wrapper intact.
        if (frame.size >= 21 && frame[0] == 0x55.toByte() && frame[1] == 0xCC.toByte() &&
            frame[2] == 0x30.toByte() && frame[3] == 0x75.toByte()
        ) {
            val len = (frame[4].toInt() and 0xFF) or ((frame[5].toInt() and 0xFF) shl 8) or
                ((frame[6].toInt() and 0xFF) shl 16) or ((frame[7].toInt() and 0xFF) shl 24)
            if (len >= 13 && 8 + len <= frame.size) {
                val inner = frame.copyOfRange(8, 8 + len)
                val routed = routeInnerFrame(inner)
                if (routed === inner) return frame
                val out = frame.copyOf()
                System.arraycopy(routed, 0, out, 8, routed.size)
                return out
            }
        }
        return routeInnerFrame(frame)
    }

    private fun routeInnerFrame(frame: ByteArray): ByteArray {
        if (frame.size < 13) return frame
        val dst = frame[5].toInt() and 0xFF
        if ((dst and 0xE0) != 0) return frame
        val routed = learnedRoutes.destination(dst)
        if (routed == dst) return frame
        val out = frame.copyOf()
        out[5] = routed.toByte()
        val crc = DumlBuilder.crc16(out, 0, out.size - 2)
        out[out.size - 2] = (crc and 0xFF).toByte()
        out[out.size - 1] = ((crc shr 8) and 0xFF).toByte()
        return out
    }

    private fun receiveDatagrams(
        socket: LocalSocket, requests: List<ByteArray>, windowMs: Int, discovery: Boolean = false
    ): ByteArray {
        val data = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        val deadline = System.nanoTime() + windowMs * 1_000_000L
        while (data.size() < 65536) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) break
            val n = try {
                // Some Android builds surface a datagram timeout as a plain IOException.
                socket.soTimeout = (remaining / 1_000_000L).toInt().coerceAtLeast(1)
                socket.inputStream.read(buf)
            } catch (_: java.net.SocketTimeoutException) {
                continue
            } catch (_: IOException) {
                break
            }
            if (n <= 0) break
            data.write(buf, 0, n)
            val bytes = data.toByteArray()
            learnedRoutes.record(bytes)
            if (requests.any { DumlBuilder.findResponse(it, bytes, discovery) != null }) return bytes
        }
        return data.toByteArray()
    }

    // --- Internal helpers ---

    /**
     * Sends a single frame via TCP. Used for FCC, CE, LED, device info.
     * Waits for the ACK so the controller has time to process the frame, and
     * returns whatever was read so the caller can classify it.
     *
     * @param waitForAck false = a single short read (the fast apply path, same
     *   timing as before); true = keep reading until a matching response shows
     *   up or [readWindowMs] elapses (diagnostic path).
     * @return (write succeeded, bytes read back — possibly empty)
     */
    private fun sendOneFrameCapture(
        frame: ByteArray,
        readWindowMs: Int,
        port: Int = PORT,
        waitForAck: Boolean = false
    ): Pair<Boolean, ByteArray> {
        var socket: Socket? = null
        try {
            socket = Socket()
            socket.connect(InetSocketAddress(HOST, port), CONNECT_TIMEOUT_MS)
            socket.tcpNoDelay = true
            // Fast path: keep the ACK read timeout tight — the proxy replies
            // within tens of milliseconds on a healthy link, and a long timeout
            // only slows down the apply.
            socket.soTimeout = if (waitForAck) 60 else maxOf(readWindowMs.coerceAtMost(120), 20)

            socket.getOutputStream().apply { write(frame); flush() }

            val input = socket.getInputStream()
            if (!waitForAck) {
                // Fast path: one read into the shared buffer, then a right-sized
                // copy. The controller is resource-constrained and this runs 42
                // times per apply and every keepalive tick, so no per-frame
                // stream object is allocated here.
                val n = try { input.read(ackBuffer) } catch (_: IOException) { -1 }
                val data = if (n > 0) ackBuffer.copyOf(n) else EMPTY_BYTES
                if (data.isNotEmpty()) learnedRoutes.record(data)
                return true to data
            }
            val acc = ByteArrayOutputStream()
            val buf = ByteArray(2048)
            val deadline = System.currentTimeMillis() + readWindowMs
            while (System.currentTimeMillis() < deadline && acc.size() < 65536) {
                try {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n > 0) {
                        acc.write(buf, 0, n)
                        learnedRoutes.record(acc.toByteArray())
                        if (DumlBuilder.findResponse(frame, acc.toByteArray()) != null) break
                    }
                } catch (_: java.net.SocketTimeoutException) { /* read timeout — keep waiting */ }
                  catch (_: IOException) { break /* connection reset — stop reading */ }
            }
            return true to acc.toByteArray()
        } catch (_: IOException) { return false to EMPTY_BYTES }
        finally { try { socket?.close() } catch (_: IOException) {} }
    }

    private fun byteAt(frame: ByteArray, i: Int): Int =
        if (i < frame.size) frame[i].toInt() and 0xFF else 0

    /** Reused ACK read buffer — one read per fast-path frame, no per-frame stream. */
    private val ackBuffer = ByteArray(2048)

    companion object {
        /** Routes learned from received frames, shared by every transport instance. */
        internal val learnedRoutes = FccRouting.Observations()

        private val EMPTY_BYTES = ByteArray(0)
        private const val HOST = "127.0.0.1"
        const val PORT = 40009       // Standard DUML proxy port (FCC, CE, device info)
        const val PORT_LED = 40007   // LED control port
        const val PORT_ALT_1 = 8901  // RC Pro 2 / RC Plus alternate port
        const val PORT_ALT_2 = 8902
        const val PORT_ALT_3 = 8903
        const val PORT_ALT_4 = 8904
        /** Local wireless-link router. */
        private const val WLM_ABSTRACT = "/duss/mb/0x205"

        /** Route-discovery read window. */
        private const val DISCOVERY_WINDOW_MS = 1200L

        /** TCP connect timeout for all socket opens to the DUML proxy. */
        private const val CONNECT_TIMEOUT_MS = 2000

        /**
         * A serial is usable if it is 8–32 chars, alphanumeric, and not the
         * literal "unknown". Accepts formats beyond the printed 1581… serial
         * (e.g. the serial returned by an active version/serial query).
         */
        fun isValidSerial(serial: String?): Boolean {
            if (serial.isNullOrBlank()) return false
            if (serial.equals("unknown", ignoreCase = true)) return false
            if (serial.length < 8 || serial.length > 32) return false
            return serial.all { it.isLetterOrDigit() }
        }

        /**
         * A frame series counts as sent only if it was non-empty and every
         * single write succeeded. A partial send is a failed apply, not a
         * success — this is what stops the app from reporting "FCC enabled"
         * when the link dropped after the first of 42 writes.
         */
        internal fun allFramesSucceeded(results: List<Boolean>): Boolean =
            results.isNotEmpty() && results.all { it }
    }
}

/**
 * Pure serial parsing, kept free of sockets so it can be unit-tested.
 *
 * The proxy stream is binary: a printed serial is frequently followed by a
 * checksum byte that happens to be alphanumeric, so a single regex match may
 * carry extra trailing characters. Occurrences are therefore collected over
 * the whole listen window and resolved by agreement between them.
 */
internal object SerialParser {
    /** The printed aircraft serial pattern (starts 1581, 16–22 chars). */
    private val SERIAL_REGEX = Regex("1581[0-9A-Z]{12,18}")
    /** Marker for length-prefixed telemetry chunks: 55 CC 30 75. */
    private val CHUNK_MAGIC = byteArrayOf(0x55, 0xCC.toByte(), 0x30, 0x75)
    private const val MIN_SERIAL_LEN = 14

    /** One regex hit; [terminated] means a non-alphanumeric byte follows it. */
    data class Candidate(val value: String, val terminated: Boolean)

    /**
     * Returns the serial found in [data], or "". With [final] false, answers
     * only once unambiguous (two identical boundary-terminated hits) so the
     * caller can stop early; with [final] true, picks the best candidate.
     */
    fun extract(data: ByteArray, final: Boolean): String {
        val candidates = findCandidates(data)
        return if (final) resolve(candidates) else resolveEarly(candidates)
    }

    /** All serial-looking hits; chunk-reassembled data is preferred when it has any. */
    fun findCandidates(data: ByteArray): List<Candidate> {
        val reassembled = reassembleChunks(data)
        if (reassembled.isNotEmpty()) {
            val fromChunks = scan(reassembled)
            if (fromChunks.isNotEmpty()) return fromChunks
        }
        return scan(data)
    }

    private fun scan(data: ByteArray): List<Candidate> {
        val text = String(data, Charsets.ISO_8859_1)
        return SERIAL_REGEX.findAll(text).map { m ->
            val next = m.range.last + 1
            Candidate(m.value, next < text.length && !isAsciiAlnum(text[next]))
        }.toList()
    }

    private fun isAsciiAlnum(c: Char) = c in '0'..'9' || c in 'A'..'Z' || c in 'a'..'z'

    /** Unambiguous already: the same boundary-terminated value seen twice. */
    fun resolveEarly(candidates: List<Candidate>): String =
        candidates.filter { it.terminated }
            .groupingBy { it.value }.eachCount()
            .filterValues { it >= 2 }
            .maxByOrNull { it.value }?.key ?: ""

    /** Picks the best serial from every occurrence seen. */
    fun resolve(candidates: List<Candidate>): String {
        if (candidates.isEmpty()) return ""
        // A hit may carry a trailing checksum byte that is alphanumeric, so a
        // boundary after it proves nothing on its own. Group hits by their
        // 14-char stem (a different stem is noise), prefer the stem seen most
        // often (boundary-terminated hits break ties), then keep the longest
        // prefix that every occurrence in that group agrees on.
        val byStem = candidates.groupBy { it.value.take(MIN_SERIAL_LEN) }
        val group = byStem.values.maxWithOrNull(
            compareBy<List<Candidate>> { it.size }.thenBy { g -> g.count { it.terminated } }
        )!!
        var prefix = group[0].value
        for (c in group) prefix = prefix.commonPrefixWith(c.value)
        return prefix
    }

    /**
     * A version-inquiry reply run is accepted only if it looks like a DJI
     * serial: starts with 1581, or 14–20 uppercase alphanumerics with at
     * least 4 digits and 2 letters.
     */
    fun looksLikeSerial(s: String): Boolean {
        if (!DumlTransport.isValidSerial(s)) return false
        if (s.startsWith("1581")) return true
        if (s.length !in 14..20) return false
        if (!s.all { it in '0'..'9' || it in 'A'..'Z' }) return false
        return s.count { it in '0'..'9' } >= 4 && s.count { it in 'A'..'Z' } >= 2
    }

    /**
     * Parses DUML frames out of [data] and returns the serial from the first
     * frame whose cmdSet is 0 and cmdId equals [expectCmdId]; printable runs
     * (8–32 chars) in its payload are accepted only if they look like a serial.
     */
    fun parseQueryResponse(data: ByteArray, expectCmdId: Int): String {
        var i = 0
        while (i < data.size) {
            if (data[i] != 0x55.toByte()) { i++; continue }
            if (i + 13 > data.size) break
            val len = (data[i + 1].toInt() and 0xFF) or ((data[i + 2].toInt() and 0x03) shl 8)
            if (len < 13 || i + len > data.size) { i++; continue }
            val cmdSet = data[i + 9].toInt() and 0xFF
            val cmdId = data[i + 10].toInt() and 0xFF
            if (cmdSet == 0 && cmdId == expectCmdId) {
                val payload = data.copyOfRange(i + 11, i + len - 2)
                val runs = printableRuns(payload, 8, 32).filter { looksLikeSerial(it) }
                val best = runs.firstOrNull { it.startsWith("1581") } ?: runs.firstOrNull()
                if (best != null) return best
            }
            i += len
        }
        return ""
    }

    /** Reassembles 55 CC 30 75 [len:u32 LE] [payload] chunks into one buffer. */
    fun reassembleChunks(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var i = indexOf(data, CHUNK_MAGIC, 0)
        while (i in 0..(data.size - 8)) {
            val len = (data[i + 4].toInt() and 0xFF) or ((data[i + 5].toInt() and 0xFF) shl 8) or
                      ((data[i + 6].toInt() and 0xFF) shl 16) or ((data[i + 7].toInt() and 0xFF) shl 24)
            val start = i + 8
            val end = if (len in 1..data.size && start + len <= data.size) start + len else start
            if (end > start) out.write(data, start, end - start)
            i = indexOf(data, CHUNK_MAGIC, maxOf(end, i + 9))
        }
        return out.toByteArray()
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray, from: Int): Int {
        if (needle.isEmpty()) return -1
        var i = maxOf(from, 0)
        val last = haystack.size - needle.size
        while (i <= last) {
            var j = 0
            while (j < needle.size && haystack[i + j] == needle[j]) j++
            if (j == needle.size) return i
            i++
        }
        return -1
    }

    private fun printableRuns(data: ByteArray, min: Int, max: Int): List<String> {
        val runs = ArrayList<String>()
        val sb = StringBuilder()
        fun flush() { if (sb.length in min..max) runs.add(sb.toString()); sb.setLength(0) }
        for (b in data) {
            val c = b.toInt() and 0xFF
            if (c in 33..126) sb.append(c.toChar()) else flush()
        }
        flush()
        return runs
    }
}