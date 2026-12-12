package com.freefcc.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers DumlBuilder.findResponse / classifyAck — how the app decides, per
 * written FCC frame, whether the target accepted it, rejected it, or never
 * answered. This is the data the FCC diagnostic report is built from.
 */
class AckClassificationTest {

    private val builder = DumlBuilder()

    private fun request(): ByteArray = builder.buildFrame(
        DumlFrame(sender = 130, cmdType = 32, cmdSet = 6, cmdId = 114, dst = 6, payload = byteArrayOf(0, 0, 0, 0, 0, 1, 0))
    )

    /** Builds a well-formed response to [req]: routing reversed, same seq, response bit set. */
    private fun responseTo(req: ByteArray, payload: ByteArray): ByteArray {
        val resp = builder.buildFrame(
            DumlFrame(
                sender = req[5].toInt() and 0xFF,
                cmdType = 0x80,
                cmdSet = req[9].toInt() and 0xFF,
                cmdId = req[10].toInt() and 0xFF,
                dst = req[4].toInt() and 0xFF,
                payload = payload
            )
        )
        // Copy the request's sequence number and recompute the CRC-16.
        resp[6] = req[6]; resp[7] = req[7]
        val crc = DumlBuilder.crc16(resp, 0, resp.size - 2)
        resp[resp.size - 2] = (crc and 0xFF).toByte()
        resp[resp.size - 1] = ((crc shr 8) and 0xFF).toByte()
        return resp
    }

    @Test
    fun okAck_isAckOk() {
        val req = request()
        val r = DumlBuilder.classifyAck(req, true, responseTo(req, byteArrayOf(0x00)))
        assertEquals(AckStatus.ACK_OK, r.status)
        assertEquals(0, r.retCode)
    }

    @Test
    fun nonZeroRetCode_isRejected() {
        val req = request()
        val r = DumlBuilder.classifyAck(req, true, responseTo(req, byteArrayOf(0xE0.toByte(), 0x01)))
        assertEquals(AckStatus.ACK_ERROR, r.status)
        assertEquals(0xE0, r.retCode)
    }

    @Test
    fun emptyPayloadResponse_isOkWithoutCode() {
        val req = request()
        val r = DumlBuilder.classifyAck(req, true, responseTo(req, ByteArray(0)))
        assertEquals(AckStatus.ACK_OK, r.status)
        assertNull(r.retCode)
    }

    @Test
    fun responseBuriedInTelemetry_isFound() {
        val req = request()
        val noise = byteArrayOf(0x55, 0x01, 0x02, 0x33, 0x44) + ByteArray(40) { it.toByte() }
        val data = noise + responseTo(req, byteArrayOf(0x00)) + byteArrayOf(0x55, 0x10)
        assertNotNull(DumlBuilder.findResponse(req, data))
        assertEquals(AckStatus.ACK_OK, DumlBuilder.classifyAck(req, true, data).status)
    }

    @Test
    fun responseToDifferentRequest_isUnmatched() {
        val req = request()
        val other = request() // different sequence number
        val r = DumlBuilder.classifyAck(req, true, responseTo(other, byteArrayOf(0x00)))
        assertEquals(AckStatus.UNMATCHED, r.status)
        assertTrue(r.bytes.isNotEmpty())
    }

    @Test
    fun nothingRead_isNoReply() {
        assertEquals(AckStatus.NO_REPLY, DumlBuilder.classifyAck(request(), true, ByteArray(0)).status)
    }

    @Test
    fun failedWrite_isWriteFailed() {
        assertEquals(AckStatus.WRITE_FAILED, DumlBuilder.classifyAck(request(), false, ByteArray(0)).status)
    }

    @Test
    fun summary_countsEachStatus() {
        fun ack(s: AckStatus) = FrameAck(0, 0, 6, 114, 6, s, null, ByteArray(0))
        val report = SendReport(true, listOf(ack(AckStatus.ACK_OK), ack(AckStatus.ACK_OK), ack(AckStatus.ACK_ERROR), ack(AckStatus.NO_REPLY)))
        assertEquals("ACKs: 2 ok, 1 rejected, 0 unmatched, 1 no reply (of 4)", report.summary())
    }

    @Test
    fun maskSerial_hidesMiddle() {
        assertEquals("1581**********AB", DiagnosticReport.maskSerial("1581123456789XAB"))
        assertEquals("not detected", DiagnosticReport.maskSerial(""))
        // Short model-code serials are masked too — reports are posted publicly.
        assertEquals("***41", DiagnosticReport.maskSerial("WA341"))
        assertEquals("**", DiagnosticReport.maskSerial("AB"))
    }

    @Test
    fun reportContainsOneRowPerFrame() {
        val acks = listOf(
            FrameAck(0, 0, 0x10, 0x58, 0x12, AckStatus.ACK_OK, 0, byteArrayOf(0)),
            FrameAck(0, 1, 0x06, 0x72, 0x06, AckStatus.ACK_ERROR, 0xE0, byteArrayOf(0xE0.toByte()))
        )
        val text = DiagnosticReport.format("1.5.6", "rc331", 40009, "", "2026-12-02 12:00:00",
            listOf("Controller" to "no response"), SendReport(true, acks))
        assertTrue(text.contains(" 1  10  58  12   ACK_OK        00   00"))
        assertTrue(text.contains(" 2  06  72  06   ACK_ERROR     e0   e0"))
        assertTrue(text.contains("Aircraft S/N: not detected"))
    }
}
