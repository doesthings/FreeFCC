package com.freefcc.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The DUML proxy streams unrelated telemetry on the same connection as the
 * reply. v1.6.0 only looked at the first frame read back, so every query
 * reported "no response" whenever a telemetry push arrived first (which is
 * what every diagnostic report from users showed). These pin the scanner
 * that replaced it.
 */
class ResponseScanTest {

    private fun frame(sender: Int, dst: Int, seq: Int, cmdType: Int, set: Int, id: Int, payload: ByteArray): ByteArray {
        val len = payload.size + 13
        val out = ByteArray(len)
        out[0] = 0x55
        out[1] = (len and 0xFF).toByte()
        out[2] = (((len shr 8) and 0x03) or 0x04).toByte()
        out[3] = DumlBuilder.crc8(out, 0, 3).toByte()
        out[4] = sender.toByte(); out[5] = dst.toByte()
        out[6] = (seq and 0xFF).toByte(); out[7] = ((seq shr 8) and 0xFF).toByte()
        out[8] = cmdType.toByte(); out[9] = set.toByte(); out[10] = id.toByte()
        System.arraycopy(payload, 0, out, 11, payload.size)
        val crc = DumlBuilder.crc16(out, 0, 11 + payload.size)
        out[len - 2] = (crc and 0xFF).toByte(); out[len - 1] = ((crc shr 8) and 0xFF).toByte()
        return out
    }

    // Region query as the app sends it: 0x82 -> 0x09, 07:19.
    private val request = frame(0x82, 0x09, 0x0d9c, 0x20, 0x07, 0x19, ByteArray(0))
    private val reply = frame(0x09, 0x82, 0x0d9c, 0x80, 0x07, 0x19, byteArrayOf(0x00, 0x41, 0x55, 0x00))
    // The kind of push seen in user reports: 0xa2 -> 0x82, 06:ae.
    private val telemetry = frame(0xa2, 0x82, 0x0da0, 0x00, 0x06, 0xae, byteArrayOf(0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0))

    @Test
    fun replyAfterTelemetry_isFound() {
        val payload = DumlBuilder.findResponse(request, telemetry + telemetry + reply)
        assertArrayEquals(byteArrayOf(0x00, 0x41, 0x55, 0x00), payload)
        assertEquals("AU", ApplyPolicy.parseRegionCode(payload))
    }

    @Test
    fun telemetryOnly_isNotAReply() {
        assertNull(DumlBuilder.findResponse(request, telemetry + telemetry))
    }

    @Test
    fun telemetryOnly_isClassifiedUnmatched() {
        assertEquals(AckStatus.UNMATCHED, DumlBuilder.classifyAck(request, true, telemetry).status)
        assertEquals(AckStatus.ACK_OK, DumlBuilder.classifyAck(request, true, telemetry + reply).status)
    }

    @Test
    fun djiVersionFormat_matchesDjiFly() {
        assertEquals("01.00.0900", DiagnosticReport.formatDjiVersion(0x01000900L))
        assertEquals("10.00.0800", DiagnosticReport.formatDjiVersion(0x0A000800L))
        assertEquals("01.00.1000", DiagnosticReport.formatDjiVersion(0x01000A00L))
    }
}
