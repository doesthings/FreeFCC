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

    private fun parse(data: ByteArray, model: String, viaWlm: Boolean) =
        FccRouting.Observations().result(model, viaWlm, data)

    @Test fun multipleGroupsAndExplicitIndexes() {
        val path = parse(table, "rc331", true)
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
            val path = parse(table, model, model != "rc331")
            assertFalse(path.datagram)
            assertEquals(150L, path.frameDelay)
            assertEquals(400L, path.roundDelay)
            assertEquals(0x49, path.destination(9))
        }
    }

    @Test fun noPartialOrUnrelatedRoutesOnLegacyLinks() {
        for (length in 0 until table.size) {
            assertSame(FccRouting.legacy, parse(table.copyOf(length), "rc331", true))
        }
        for (offset in listOf(0,3,6,9,11,18,20,26,35,36)) {
            val bad = table.clone().apply { this[offset] = -1 }
            assertSame("byte $offset", FccRouting.legacy, parse(bad, "rc331", true))
        }
        val unrelated = table.clone().apply { this[22]=2; this[24]=2; this[38]=2; this[40]=2 }
        assertSame(FccRouting.legacy, parse(unrelated, "rc331", true))
        for (d in 0..255) assertEquals(d, FccRouting.legacy.destination(d))
    }

    @Test fun conflictingIndicesDoNotRedirectTheDevice() {
        val ambiguous = table.clone().apply { this[24] = 9 }
        val path = parse(ambiguous, "rc331", true)
        assertEquals(9, path.destination(9))
        assertEquals(0x26, path.destination(6))
    }

    private val builder = DumlBuilder()
    private fun telemetry(sender: Int) =
        builder.buildFrame(DumlFrame(sender, 0, 3, 12, 130, byteArrayOf(1)))

    @Test fun passiveSendersRequireDistinctPacketsAndDoNotOutliveDiscovery() {
        val seen = FccRouting.Observations()
        val frame = telemetry(0x49)
        seen.record(byteArrayOf(85, 127, 4) + frame + frame)
        assertSame(FccRouting.legacy, seen.result("rc331", true))
        seen.record(telemetry(0x49))
        val wireless = seen.result("rc331", true)
        assertTrue(wireless.datagram)
        assertEquals(0x49, wireless.destination(9))
        assertEquals(0x69, wireless.destination(0x69))
        assertFalse(seen.result("rm700", true).datagram)
        assertSame(FccRouting.legacy, FccRouting.Observations().result("rc331", true))
        seen.record(telemetry(0x69))
        assertSame(FccRouting.legacy, seen.result("rc331", false))
        assertEquals(0x49, wireless.destination(9))
    }

    @Test fun staleDirectedRepliesAndDamagedOrUnrelatedTrafficCannotSelectRoutes() {
        val seen = FccRouting.Observations()
        repeat(2) {
            seen.record(telemetry(0x49).apply { this[11]++ } + telemetry(0x42) + telemetry(9))
            seen.record(builder.buildFrame(DumlFrame(0x83,128,0,184,42,table)))
            seen.record(builder.buildFrame(DumlFrame(0x83,128,0,184,31,table.copyOf(22))))
            seen.record(builder.buildFrame(DumlFrame(3,0,0,184,31,table)))
        }
        assertSame(FccRouting.legacy, seen.result("rc331", true))
    }

    @Test fun broadcastTableOverridesAmbiguousTrafficButNotExplicitAddresses() {
        val seen = FccRouting.Observations()
        seen.record(telemetry(0x69) + telemetry(0x69))
        seen.record(builder.buildFrame(DumlFrame(3,128,0,184,31,table)))
        val path = seen.result("rc331", false)
        assertEquals(0x49, path.destination(9))
        assertEquals(0x92, path.destination(0x92))
        assertFalse(path.datagram)
        val compact = path.forMode(FccMode.COMPACT, "rc331", true)
        assertTrue(compact.compact)
        assertTrue(compact.datagram)
        assertEquals(0x49, compact.destination(9))
    }

    @Test fun directReplyWinsAndMissingEntriesCanUseObservedSenders() {
        val seen = FccRouting.Observations()
        seen.record(telemetry(0x69) + telemetry(0x69) + telemetry(0x27) + telemetry(0x27))
        val path = seen.result("rm510", false, table)
        assertEquals(0x49, path.destination(9))
        assertEquals(0x27, path.destination(7))
        assertEquals(0x83, path.destination(3))
        assertFalse(path.datagram)
    }

    @Test fun partialDirectTableCanUseMissingBroadcastAddressesWithoutOverridingConflicts() {
        val seen = FccRouting.Observations()
        seen.record(builder.buildFrame(DumlFrame(3, 128, 0, 184, 31, table)))
        val partial = table.clone().apply {
            this[22] = 0
            this[24] = 9
            this[40] = 9
        }
        val path = seen.result("rc331", true, partial)
        assertEquals(9, path.destination(9))
        assertEquals(0x83, path.destination(3))
        assertEquals(0xf2, path.destination(18))
        assertEquals(0x26, path.destination(6))
    }

    @Test fun tableOnEitherLinkBeatsPassiveAddressesAndDirectReplyComesFirst() {
        val passive = FccRouting.Observations().apply { record(telemetry(0x69) + telemetry(0x69)) }
        val advertised = FccRouting.Observations().apply {
            record(builder.buildFrame(DumlFrame(3, 128, 0, 184, 31, table)))
        }
        val wireless = passive.result("rc331", true)
        val tcp = advertised.result("rc331", false)
        assertSame(tcp, wireless.preferStronger(tcp))
        assertSame(wireless, wireless.preferStronger(FccRouting.legacy))
        val direct = parse(table, "rc331", false)
        val broadcast = advertised.result("rc331", true)
        assertSame(direct, broadcast.preferStronger(direct))
        assertSame(broadcast, broadcast.preferStronger(tcp))
        assertSame(broadcast, broadcast.preferStronger(passive.result("rc331", false)))
    }

    @Test fun wirelessOnlyNeedsUsableRouteAndNeverFallsBackToTcp() {
        assertFalse(FccRouting.legacy.wirelessOnly)
        assertFalse(parse(table, "rm510", true).wirelessOnly)
        assertFalse(parse(table, "RM700", true).wirelessOnly)
        assertFalse(parse(table, "rc331", false).wirelessOnly)
        assertFalse(FccRouting.legacy.forMode(FccMode.NEW_FW, "rc331", true).wirelessOnly)
        assertTrue(parse(table, "rc331", true).wirelessOnly)
    }

    @Test fun forcedNewFirmwareUsesLinkTimingEvenWithoutRoutes() {
        val legacy = FccRouting.legacy
        assertSame(legacy, legacy.forMode(FccMode.AUTO, "rc331", true))
        for (model in listOf("rm510", "RM700", "rc331")) {
            val full = legacy.forMode(FccMode.NEW_FW, model, true)
            assertTrue(full.routed)
            assertFalse(full.compact)
            assertEquals(model == "rc331", full.datagram)
            assertEquals(9, full.destination(9))
            assertEquals(if (full.datagram) 50L else 150L, full.frameDelay)
        }
        assertFalse(legacy.forMode(FccMode.NEW_FW, "rc331", false).datagram)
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
