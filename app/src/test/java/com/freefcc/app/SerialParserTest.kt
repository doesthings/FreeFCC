package com.freefcc.app

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

class SerialParserTest {
    private val serial = "1581F6Z9C23AB00123AB"

    private fun bytes(vararg parts: Any): ByteArray {
        val out = ByteArrayOutputStream()
        for (p in parts) when (p) {
            is String -> out.write(p.toByteArray(Charsets.ISO_8859_1))
            is Int -> out.write(p)
            is ByteArray -> out.write(p)
        }
        return out.toByteArray()
    }

    private fun chunk(payload: ByteArray): ByteArray {
        val n = payload.size
        return bytes(byteArrayOf(0x55, 0xCC.toByte(), 0x30, 0x75),
            n and 0xFF, (n shr 8) and 0xFF, 0, 0, payload)
    }

    private fun duml(cmdId: Int, payload: ByteArray): ByteArray {
        val len = 13 + payload.size
        val f = ByteArray(len)
        f[0] = 0x55
        f[1] = (len and 0xFF).toByte()
        f[2] = ((len shr 8) and 0x03).toByte()
        f[9] = 0
        f[10] = cmdId.toByte()
        payload.copyInto(f, 11)
        return f
    }

    @Test fun trailingCrcByteIsDroppedWhenFramesAgree() {
        // CRC byte differs per frame and is alphanumeric.
        val data = bytes(0x10, serial, "4", 0x02, serial, "X", 0x03, serial, "9")
        assertEquals(serial, SerialParser.extract(data, final = true))
    }

    @Test fun terminatedOccurrencesWinOverGreedyOnes() {
        val data = bytes(serial, "7", 0x01, serial, 0x00, 0x05, serial, 0x00)
        assertEquals(serial, SerialParser.extract(data, final = true))
    }

    @Test fun majorityVoteAcrossFrames() {
        val data = bytes(serial, 0x00, "zz", serial, 0x00, "15819999999999AAAA", 0x00, serial, 0x01)
        assertEquals(serial, SerialParser.extract(data, final = true))
    }

    @Test fun earlyReturnNeedsTwoTerminatedMatches() {
        assertEquals("", SerialParser.extract(bytes(serial, 0x00), final = false))
        assertEquals(serial, SerialParser.extract(bytes(serial, 0x00, 1, serial, 0x00), final = false))
        // Unterminated greedy hits are not trusted early.
        assertEquals("", SerialParser.extract(bytes(serial, "4", serial, "4"), final = false))
    }

    @Test fun serialInsideLengthPrefixedChunks() {
        val data = bytes(0x01, 0x02, chunk(bytes(0x07, serial, 0x00, 0x09)), chunk(bytes(0x08, 0x08)))
        assertEquals(serial, SerialParser.extract(data, final = true))
    }

    @Test fun serialSplitAcrossChunksIsReassembled() {
        val data = bytes(chunk(bytes(0x01, serial.substring(0, 9))), chunk(bytes(serial.substring(9), 0x00)))
        assertEquals(serial, SerialParser.extract(data, final = true))
    }

    @Test fun hardwareVersionStringIsRejected() {
        val reply = duml(0x01, bytes(0x00, "HW0123456789", 0x00, "wm240.v01.02", 0x00))
        assertEquals("", SerialParser.parseQueryResponse(reply, 1))
    }

    @Test fun queryReplyWithSerialIsAccepted() {
        assertEquals(serial, SerialParser.parseQueryResponse(duml(0x01, bytes(0x00, "HW0123456789", 0x00, serial, 0x00)), 1))
        // Non-1581 serial shaped like a DJI serial: 14-20 upper-case, >=4 digits, >=2 letters.
        assertEquals("0ABCD1234567890", SerialParser.parseQueryResponse(duml(0x01, bytes(0x00, "0ABCD1234567890", 0x00)), 1))
    }

    @Test fun noSerialReturnsEmpty() {
        assertEquals("", SerialParser.extract(bytes(0x55, 0x1A, 0x04, "hello world 1234", 0x00), final = true))
        assertEquals("", SerialParser.extract(ByteArray(0), final = true))
    }

    @Test fun manualEntryValidationUnchanged() {
        assertEquals(true, DumlTransport.isValidSerial("HW0123456789"))
        assertEquals(false, DumlTransport.isValidSerial("unknown"))
    }
}
