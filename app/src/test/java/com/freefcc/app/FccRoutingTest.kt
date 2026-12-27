package com.freefcc.app

import org.junit.Assert.*
import org.junit.Test

class FccRoutingTest {
    // Two groups, one variable-length record each. Pairs are index, then device.
    private val table = byteArrayOf(
        0,0,0,1,0,0, 35,0,
        1,14,0, 1,0, 0,0,0,0,0,1,66, 2, 2,9, 4,3,
        2,15,0, 1,0, 0,0,0,0,0,0, 3, 1,6, 7,18, 0,7
    )

    @Test fun multipleGroupsAndExplicitIndexes() {
        val path = FccRouting.parse(table, "rc331", true)
        assertTrue(path.datagram)
        assertEquals(0x49, path.destination(9))
        assertEquals(0x83, path.destination(3))
        assertEquals(0x26, path.destination(6))
        assertEquals(0xf2, path.destination(18))
        assertEquals(7, path.destination(7))
        assertEquals(146, path.destination(146))
        assertEquals(111, path.destination(111))
        assertEquals(50L, path.frameDelay)
        assertEquals(150L, path.roundDelay)
    }

    @Test fun tcpControllersAndTcpOnlyDiscoveryUseRoutedTiming() {
        for (model in listOf("rm510", "RM700", "rc331")) {
            val path = FccRouting.parse(table, model, model != "rc331")
            assertFalse(path.datagram)
            assertEquals(150L, path.frameDelay)
            assertEquals(400L, path.roundDelay)
            assertEquals(0x49, path.destination(9))
        }
    }

    @Test fun noPartialOrUnrelatedRoutesOnLegacyLinks() {
        for (length in 0 until table.size) {
            assertSame(FccRouting.legacy, FccRouting.parse(table.copyOf(length), "rc331", true))
        }
        for (offset in listOf(0,3,6,9,11,18,20,26,35,36)) {
            val bad = table.clone().apply { this[offset] = -1 }
            assertSame("byte $offset", FccRouting.legacy, FccRouting.parse(bad, "rc331", true))
        }
        val unrelated = table.clone().apply { this[22]=2; this[24]=2; this[38]=2; this[40]=2 }
        assertSame(FccRouting.legacy, FccRouting.parse(unrelated, "rc331", true))
        for (d in 0..255) assertEquals(d, FccRouting.legacy.destination(d))
    }

    @Test fun conflictingIndicesDoNotRedirectTheDevice() {
        val ambiguous = table.clone().apply { this[24] = 9 }
        val path = FccRouting.parse(ambiguous, "rc331", true)
        assertEquals(9, path.destination(9))
        assertEquals(0x26, path.destination(6))
    }

    @Test fun routeInquiryAcceptsIndexedSenderButNotNoiseOrStaleReplies() {
        val request = DumlBuilder().buildFrame(DumlFrame(42,64,0,184,3,byteArrayOf()))
        fun reply(sender: Int, payload: ByteArray = table): ByteArray {
            val bytes = DumlBuilder().buildFrame(DumlFrame(sender,128,0,184,42,payload))
            request.copyInto(bytes,6,6,8)
            val crc = DumlBuilder.crc16(bytes,0,bytes.size-2)
            bytes[bytes.lastIndex-1] = crc.toByte()
            bytes[bytes.lastIndex] = (crc shr 8).toByte()
            return bytes
        }
        val valid = reply(0x83)
        val noise = reply(0x86) + valid.clone().apply { this[12] = 1 } +
            reply(3, byteArrayOf(1)) + reply(3, table.copyOf(30))
        assertNull(DumlBuilder.findResponse(request, valid))
        assertNull(DumlBuilder.findResponse(request, noise, discovery = true))
        assertArrayEquals(table, DumlBuilder.findResponse(request, noise + valid, discovery = true))
        request[6]++
        assertNull(DumlBuilder.findResponse(request, valid, discovery = true))
    }
}
