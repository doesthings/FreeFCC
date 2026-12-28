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
        // A short prefix carries no complete route pair, so it stays legacy.
        for (length in 0 until 23) {
            assertSame(FccRouting.legacy, parse(table.copyOf(length), "rc331", true))
        }
        // Longer prefixes follow the lenient parser: any route read from a
        // prefix must agree with the full table (never a bogus index).
        val full = FccRouting.decode(table)!!
        for (length in 23 until table.size) {
            val partial = FccRouting.decode(table.copyOf(length))
            if (partial != null) {
                for (type in partial.indices) {
                    assertTrue("prefix $length type $type", partial[type] == 0 || partial[type] == full[type])
                }
            }
        }
        // Corrupted bytes never produce an out-of-range route.
        for (offset in listOf(0,3,6,9,11,18,20,26,35,36)) {
            val bad = table.clone().apply { this[offset] = -1 }
            FccRouting.decode(bad)?.forEach { assertTrue(it == 0 || it in 1..7) }
        }
        // Routes are learned for every component type, not only the FCC targets.
        val otherTypes = table.clone().apply { this[22]=2; this[24]=2; this[38]=2; this[40]=2 }
        val learned = parse(otherTypes, "rc331", true)
        assertTrue(learned.routed)
        assertEquals(0xE2, learned.destination(2))
        assertEquals(0x09, learned.destination(9))
        for (d in 0..255) assertEquals(d, FccRouting.legacy.destination(d))
    }

    @Test fun laterTableEntryOverwritesEarlierRoute() {
        val ambiguous = table.clone().apply { this[24] = 9 }
        val path = parse(ambiguous, "rc331", true)
        assertEquals(0x89, path.destination(9))
        assertEquals(0x26, path.destination(6))
    }

    private val builder = DumlBuilder()
    private fun telemetry(sender: Int) =
        builder.buildFrame(DumlFrame(sender, 0, 3, 12, 130, byteArrayOf(1)))

    @Test fun singleObservedSenderLearnsRouteAndSurvivesDiscovery() {
        val seen = FccRouting.Observations()
        val frame = telemetry(0x49)
        // Damage ahead of the frame must not hide it; one valid frame is enough.
        seen.record(byteArrayOf(85, 127, 4) + frame)
        val wireless = seen.result("rc331", true)
        assertTrue(wireless.routed)
        assertTrue(wireless.datagram)
        assertEquals(0x49, wireless.destination(9))
        assertEquals(0x69, wireless.destination(0x69))
        assertFalse(seen.result("rm700", true).datagram)
        assertSame(FccRouting.legacy, FccRouting.Observations().result("rc331", true))
        // A later observation overwrites the route; a snapshot is per apply.
        seen.record(telemetry(0x69))
        assertEquals(0x49, wireless.destination(9))
        val updated = seen.result("rc331", false)
        assertEquals(0x69, updated.destination(9))
        assertFalse(updated.datagram)
    }

    @Test fun damagedTrafficIsIgnoredAndRouteTableMergesFromDiscoveryReply() {
        val seen = FccRouting.Observations()
        val damaged = telemetry(0x49).apply { this[lastIndex] = (this[lastIndex] + 1).toByte() }
        seen.record(damaged)
        assertSame(FccRouting.legacy, seen.result("rc331", true))
        // Incidental route-table frames only teach their sender; the table is
        // merged from the discovery reply payload.
        seen.record(builder.buildFrame(DumlFrame(0x83,128,0,184,42,table)))
        assertEquals(0x83, seen.result("rc331", true).destination(3))
        val routed = seen.result("rc331", true, table)
        assertEquals(0x49, routed.destination(9))
        assertEquals(0x83, routed.destination(3))
    }

    @Test fun mergeFromCombinesObservationsFromBothLinks() {
        val wireless = FccRouting.Observations().apply { record(telemetry(0x49)) }
        val tcp = FccRouting.Observations().apply { record(telemetry(0x27)) }
        tcp.mergeFrom(wireless)
        val routed = tcp.result("rc331", false)
        assertEquals(0x49, routed.destination(9))
        assertEquals(0x27, routed.destination(7))
    }

    @Test fun routeTableMergesOverTelemetryButNotExplicitAddresses() {
        val seen = FccRouting.Observations()
        seen.record(telemetry(0x69) + telemetry(0x69))
        assertEquals(0x69, seen.result("rc331", false).destination(9))
        val path = seen.result("rc331", false, table)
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

    @Test fun partialDirectTableMergesWithBroadcastRoutesLastWins() {
        val seen = FccRouting.Observations()
        seen.learnTable(table)
        val partial = table.clone().apply {
            this[22] = 0
            this[24] = 9
            this[40] = 9
        }
        val path = seen.result("rc331", true, partial)
        assertEquals(0xE9, path.destination(9))
        assertEquals(0x83, path.destination(3))
        assertEquals(0xf2, path.destination(18))
        assertEquals(0x26, path.destination(6))
    }

    @Test fun tableOnEitherLinkBeatsPassiveAddressesAndDirectReplyComesFirst() {
        val passive = FccRouting.Observations().apply { record(telemetry(0x69) + telemetry(0x69)) }
        val advertised = FccRouting.Observations().apply { learnTable(table) }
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

    @Test fun fallbackToTcpKeepsRoutesAndProfileButSwitchesTransport() {
        val routed = parse(table, "rc331", true)
        assertTrue(routed.datagram)
        val tcp = routed.fallbackToTcp()
        assertFalse(tcp.datagram)
        assertEquals(150L, tcp.frameDelay)
        assertEquals(400L, tcp.roundDelay)
        assertEquals(routed.destination(9), tcp.destination(9))
        assertFalse(tcp.wirelessOnly)
        // Already-TCP routing is returned unchanged.
        val legacy = FccRouting.legacy.fallbackToTcp()
        assertSame(FccRouting.legacy, legacy)
        // New FW keeps its frame count and timing switches to the TCP rates.
        val nf = FccRouting.legacy.forMode(FccMode.NEW_FW, "rc331", true).fallbackToTcp()
        assertFalse(nf.datagram)
        assertEquals(150L, nf.frameDelay)
        assertTrue(nf.routed)
    }

    @Test fun routeInquiryAcceptsAnyValidTableAndIgnoresDamagedOrTruncated() {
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
        val noise = valid.clone().apply { this[12] = 1 } +
            reply(3, byteArrayOf(1)) + reply(3, table.copyOf(20))
        // A strict reply match still needs the exact sequence and routing.
        assertNull(DumlBuilder.findResponse(request, valid))
        assertNull(DumlBuilder.findResponse(request, noise, discovery = true))
        assertArrayEquals(table, DumlBuilder.findResponse(request, noise + valid, discovery = true))
        // Discovery accepts any valid 0xB8 route table, whatever its sender.
        assertArrayEquals(table, DumlBuilder.findResponse(request, reply(0x86), discovery = true))
        request[6]++
        assertArrayEquals(table, DumlBuilder.findResponse(request, valid, discovery = true))
    }
}
