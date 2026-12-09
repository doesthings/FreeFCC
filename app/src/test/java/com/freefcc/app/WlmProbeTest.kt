package com.freefcc.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the fixed 24-byte wireless-link query frame produced by
 * [WlmProbe.query]: the service routes replies by the port bound in bytes
 * 8-9, so every other byte is part of the wire contract.
 */
class WlmProbeTest {

    private fun unsigned(byte: Byte): Int = byte.toInt() and 0xFF

    private fun expected(port: Int): ByteArray = byteArrayOf(
        0x21, 0x12, 0xAD.toByte(), 0xDE.toByte(),
        0x00, 0x00, 0x07, 0x0E,
        (port and 0xFF).toByte(), ((port shr 8) and 0xFF).toByte(),
        0x00, 0x00, 0x34, 0x12, 0x40, 0x00, 0x0A, 0x00, 0x51, 0x00,
        0x00, 0x00, 0x00, 0x00
    )

    private fun assertQueryShape(short: ByteArray, port: Int) {
        assertEquals("query must be exactly 24 bytes", 24, short.size)
        assertEquals(0x21, unsigned(short[0]))
        assertEquals(0x12, unsigned(short[1]))
        assertEquals(7, unsigned(short[6]))
        assertEquals(14, unsigned(short[7]))
        assertEquals("port low byte (LE)", port and 0xFF, unsigned(short[8]))
        assertEquals("port high byte (LE)", (port shr 8) and 0xFF, unsigned(short[9]))
        assertEquals(0x34, unsigned(short[12]))
        assertEquals(0x12, unsigned(short[13]))
        assertEquals(0x0A, unsigned(short[16]))
        assertEquals(0x51, unsigned(short[18]))
        // Full-frame equality: no byte other than the documented ones (and
        // the port in 8-9) may be set.
        assertArrayEquals(expected(port), short)
    }

    @Test
    fun query_port7681_hasDocumentedShape() {
        assertQueryShape(WlmProbe.query(7681), 7681)
    }

    @Test
    fun query_port7690_hasDocumentedShape() {
        assertQueryShape(WlmProbe.query(7690), 7690)
    }

    @Test
    fun query_onlyPortBytesDifferBetweenPorts() {
        val a = WlmProbe.query(7681)
        val b = WlmProbe.query(7690)
        for (i in a.indices) {
            if (i == 8 || i == 9) continue
            assertEquals("byte $i must not depend on the port", unsigned(a[i]), unsigned(b[i]))
        }
    }
}
