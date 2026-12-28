package com.freefcc.app

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/**
 * Byte-level parity checks against the link protocol conventions that were
 * recovered from captured traffic and a working implementation. Every expected
 * value here is produced by an independent port of those conventions (frame
 * encoder, CRC-8/CRC-16, route table parser, destination rewrite), so a change
 * in FreeFCC that drifts from them fails these tests.
 */
class ReferenceParityTest {

    // ---------------------------------------------------------------------
    // Independent reference implementations (kept verbatim to the recovered
    // algorithms; do not "simplify" using production helpers).
    // ---------------------------------------------------------------------

    private val refCrc8Table = IntArray(256) { i ->
        var c = i
        repeat(8) {
            val bit = c and 1
            c = c ushr 1
            if (bit != 0) c = c xor 0x8C
        }
        c and 0xFF
    }
    private val refCrc16Table = IntArray(256) { i ->
        var c = i
        repeat(8) {
            val bit = c and 1
            c = c ushr 1
            if (bit != 0) c = c xor 0x8408
        }
        c and 0xFFFF
    }
    private fun refCrc8(data: ByteArray, length: Int): Int {
        var c = 0x77
        for (i in 0 until length) c = refCrc8Table[(c xor (data[i].toInt() and 0xFF)) and 0xFF]
        return c and 0xFF
    }
    private fun refCrc16(data: ByteArray, length: Int): Int {
        var c = 0x3692
        for (i in 0 until length) c = refCrc16Table[(c xor (data[i].toInt() and 0xFF)) and 0xFF] xor (c ushr 8)
        return c and 0xFFFF
    }

    /**
     * Reference frame layout:
     *   [0]=0x55, [1]=len low, [2]=((len>>8)&3)|((version&63)<<2), [3]=CRC-8,
     *   [4]=sender, [5]=dst (after route rewrite), [6..7]=seq LE,
     *   [8]=cmdType, [9]=cmdSet, [10]=cmdId, payload, CRC-16 LE.
     */
    private fun refBuildFrame(
        sender: Int, dst: Int, cmdSet: Int, cmdId: Int, payload: ByteArray,
        cmdType: Int, seq: Int, version: Int = 1
    ): ByteArray {
        val total = payload.size + 13
        val out = ByteArray(total)
        out[0] = 0x55
        out[1] = (total and 0xFF).toByte()
        out[2] = (((total shr 8) and 3) or ((version and 63) shl 2)).toByte()
        out[3] = refCrc8(out, 3).toByte()
        out[4] = sender.toByte()
        out[5] = dst.toByte()
        out[6] = (seq and 0xFF).toByte()
        out[7] = ((seq shr 8) and 0xFF).toByte()
        out[8] = cmdType.toByte()
        out[9] = cmdSet.toByte()
        out[10] = cmdId.toByte()
        payload.copyInto(out, 11)
        val crc = refCrc16(out, total - 2)
        out[total - 2] = (crc and 0xFF).toByte()
        out[total - 1] = ((crc shr 8) and 0xFF).toByte()
        return out
    }

    /** Reference destination rewrite: only when the index bits are zero. */
    private fun refRouteDst(dst: Int, routes: Map<Int, Int>): Int {
        if (((dst ushr 5) and 7) != 0) return dst
        val type = dst and 31
        val index = routes[type] ?: return dst
        return ((index and 7) shl 5) or type
    }

    /**
     * Reference 0xB8 route-table parser. Returns (type, index) pairs in the
     * order they appear; callers apply them last-wins.
     */
    private fun refParseTable(data: ByteArray): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        if (data.size < 8) return out
        if ((data[0].toInt() and 0xFF) != 0 || (data[3].toInt() and 0xFF) != 1) return out
        fun u8(i: Int) = data[i].toInt() and 0xFF
        fun u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
        val end = minOf(data.size, u16(6) + 8)
        var group = 8
        var groups = 0
        while (group + 5 <= end && groups < 64) {
            groups++
            val groupLen = u16(group + 1)
            val recordsOffset = group + 3
            val records = u16(recordsOffset)
            val groupEnd = minOf(end, recordsOffset + groupLen)
            var recordOffset = group + 5
            var seen = 0
            while (seen < records && recordOffset + 7 <= groupEnd && seen < 256) {
                seen++
                val nameLen = u8(recordOffset + 5)
                val countOffset = recordOffset + 6 + nameLen
                if (countOffset >= groupEnd) break
                val count = u8(countOffset)
                var pairOffset = countOffset + 1
                var pairs = 0
                while (pairs < count) {
                    if (pairOffset + 2 > groupEnd) break
                    out.add((u8(pairOffset + 1)) to u8(pairOffset))
                    pairs++
                    pairOffset += 2
                }
                recordOffset = count * 2 + nameLen + 7 + recordOffset
            }
            if (groupLen <= 0) break
            group += groupLen + 3
        }
        return out
    }

    private fun refRoutesMap(data: ByteArray): IntArray? {
        val table = refParseTable(data)
        val routes = IntArray(32)
        for ((type, index) in table) if (index in 1..7 && type in routes.indices) routes[type] = index
        return if (routes.any { it > 0 }) routes else null
    }

    // ---------------------------------------------------------------------
    // Recovered profile data (fw1000 New FW 21-frame set, wm630 5-frame set)
    // ---------------------------------------------------------------------

    private data class RawFrame(val s: Int, val i: Int, val d: Int, val p: String)

    private val fw1000Frames = listOf(
        RawFrame(16, 88, 18, "030100"),
        RawFrame(6, 114, 6, "00000000000100"),
        RawFrame(3, 249, 3, "8a237103f401"),
        RawFrame(0, 0, 31, "000001"),
        RawFrame(0, 50, 111, "3131000000"),
        RawFrame(3, 175, 3, "032400000000000000"),
        RawFrame(7, 48, 9, "41550000415500000100"),
        RawFrame(7, 48, 9, "41550000415500000100"),
        RawFrame(9, 39, 9, "00024800ffff0200000000"),
        RawFrame(9, 39, 9, "00026300ffff0300000000"),
        RawFrame(7, 24, 7, "ff415500"),
        RawFrame(7, 25, 9, "c0"),
        RawFrame(3, 249, 146, "d04aeffb01"),
        RawFrame(3, 249, 146, "d04aeffb00"),
        RawFrame(0, 229, 111, "323201"),
        RawFrame(3, 249, 3, "236b820101"),
        RawFrame(3, 249, 3, "8773e68a01"),
        RawFrame(6, 140, 9, "000300"),
        RawFrame(6, 140, 9, "000100"),
        RawFrame(6, 114, 6, "000000000001ff"),
        RawFrame(16, 88, 18, "030100")
    )

    private val wm630Frames = listOf(
        RawFrame(16, 88, 18, "030100"),
        RawFrame(0, 0, 31, "000001"),
        RawFrame(7, 48, 9, "41550000415500000100"),
        RawFrame(7, 48, 9, "41550000415500000100"),
        RawFrame(16, 88, 18, "030100")
    )

    private fun hex(s: String) = ByteArray(s.length / 2) { i -> s.substring(i * 2, i * 2 + 2).toInt(16).toByte() }

    // ---------------------------------------------------------------------
    // Tests
    // ---------------------------------------------------------------------

    @Test fun crcAlgorithmsMatchReference() {
        val samples = listOf(
            byteArrayOf(),
            byteArrayOf(0x55),
            hex("550d0430"),
            ByteArray(300) { (it * 37 + 11).toByte() }
        )
        for (data in samples) {
            val n = minOf(data.size, 10)
            assertEquals("crc8 len=$n", refCrc8(data, n), DumlBuilder.crc8(data, 0, n))
            if (data.size >= 2) {
                assertEquals("crc16 len=$n", refCrc16(data, minOf(data.size - 2, 8)), DumlBuilder.crc16(data, 0, minOf(data.size - 2, 8)))
            }
        }
    }

    @Test fun fw1000FramesEncodeByteForByteLikeReference() {
        assertFramesEncodeLikeReference(fw1000Frames, seed = 0x1000)
    }

    @Test fun wm630FramesEncodeByteForByteLikeReference() {
        assertFramesEncodeLikeReference(wm630Frames, seed = 0x2000)
    }

    private fun assertFramesEncodeLikeReference(frames: List<RawFrame>, seed: Int) {
        val builder = DumlBuilder(seed)
        var seq = seed
        frames.forEachIndexed { index, f ->
            val built = builder.buildFrame(DumlFrame(130, 32, f.s, f.i, f.d, hex(f.p)))
            val expected = refBuildFrame(130, f.d, f.s, f.i, hex(f.p), 32, seq)
            assertArrayEquals("frame #$index", expected, built)
            seq = (seq + 1) and 0xFFFF
            assertEquals("frame #$index length", built.size, DumlBuilder.validFrameLength(built, 0))
        }
    }

    @Test fun shippedAssetsContainExactlyTheRecoveredProfiles() {
        val fccFile = listOf(
            File("src/main/assets/profiles/fcc.json"),
            File("app/src/main/assets/profiles/fcc.json")
        ).firstOrNull { it.isFile }
        val compactFile = listOf(
            File("src/main/assets/profiles/fcc_compact.json"),
            File("app/src/main/assets/profiles/fcc_compact.json")
        ).firstOrNull { it.isFile }
        assertNotNull("fcc.json asset not found from ${File(".").absolutePath}", fccFile)
        assertNotNull("fcc_compact.json asset not found", compactFile)

        // The android.jar org.json stub throws in local unit tests, so the
        // flat profile files are read with simple patterns.
        val frameRegex = Regex("""\{.*"s"\s*:\s*(\d+).*?"i"\s*:\s*(\d+).*?"d"\s*:\s*(\d+).*?"p"\s*:\s*"([0-9a-fA-F]*)"""")
        fun assetFrames(file: File): List<RawFrame> =
            frameRegex.findAll(file.readText().substringAfter("\"frames\"")).map { m ->
                RawFrame(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(), m.groupValues[4])
            }.toList()
        fun prop(file: File, name: String): Int =
            Regex("\"$name\"\\s*:\\s*(\\d+)").find(file.readText())!!.groupValues[1].toInt()

        assertEquals(fw1000Frames, assetFrames(fccFile!!))
        assertEquals(wm630Frames, assetFrames(compactFile!!))
        for (file in listOf(fccFile, compactFile!!)) {
            assertEquals("sender", 130, prop(file, "sender"))
            assertEquals("cmd_type", 32, prop(file, "cmd_type"))
            assertEquals("rounds", 2, prop(file, "rounds"))
        }
        // The compact set carries the recovered 150/400/80 timings; the legacy
        // 21-frame asset keeps its faster legacy timing and only switches to
        // link timing (50/150 or 150/400) when a route is known.
        assertEquals(150, prop(compactFile!!, "inter_frame_delay_ms"))
        assertEquals(400, prop(compactFile, "inter_round_delay_ms"))
        assertEquals(80, prop(compactFile, "read_window_ms"))
        assertEquals(30, prop(fccFile, "inter_frame_delay_ms"))
        assertEquals(100, prop(fccFile, "inter_round_delay_ms"))
        assertEquals(50, prop(fccFile, "read_window_ms"))
    }

    @Test fun routedDestinationsMatchReferenceRewriteForEveryFrameAndMap() {
        val maps: List<Map<Int, Int>> = listOf(
            emptyMap(),
            mapOf(2 to 5),
            mapOf(3 to 1, 6 to 2, 7 to 3, 9 to 4, 18 to 5, 31 to 6),
            mapOf(3 to 7, 6 to 1, 7 to 2, 9 to 3, 18 to 4, 31 to 5, 2 to 6),
            mapOf(15 to 3, 18 to 4, 31 to 1)
        )
        val seed = 0x1400
        var seq = seed
        for (routes in maps) {
            val builder = DumlBuilder(seed)
            seq = seed
            DumlTransport.learnedRoutes.clear()
            for ((type, idx) in routes) DumlTransport.learnedRoutes.learn(type, idx)
            try {
                for ((index, f) in fw1000Frames.withIndex()) {
                    val built = builder.buildFrame(DumlFrame(130, 32, f.s, f.i, f.d, hex(f.p)))
                    val routed = DumlTransport().routeFrame(built)
                    val expectedDst = refRouteDst(f.d, routes)
                    val expected = refBuildFrame(130, expectedDst, f.s, f.i, hex(f.p), 32, seq)
                    assertArrayEquals("map=$routes frame #$index dst=0x%02x->0x%02x".format(f.d, expectedDst), expected, routed)
                    seq = (seq + 1) and 0xFFFF
                }
            } finally {
                DumlTransport.learnedRoutes.clear()
            }
        }
    }

    @Test fun explicitIndexedDestinationsAreNeverRewritten() {
        DumlTransport.learnedRoutes.clear()
        try {
            for ((type, idx) in listOf(15 to 1, 18 to 2, 21 to 6)) DumlTransport.learnedRoutes.learn(type, idx)
            val builder = DumlBuilder(0x1800)
            for (dst in listOf(0x92, 0x6F, 0x1F, 0x7F, 0x80, 0xFF)) {
                val frame = builder.buildFrame(DumlFrame(130, 32, 3, 249, dst, byteArrayOf(1)))
                val routed = DumlTransport().routeFrame(frame)
                assertArrayEquals("explicit dst 0x%02x must stay untouched".format(dst), frame, routed)
            }
        } finally {
            DumlTransport.learnedRoutes.clear()
        }
    }

    @Test fun routeTableParserMatchesReferenceForTruncationsAndCorruptions() {
        val table = byteArrayOf(
            0,0,0,1,0,0, 35,0,
            1,14,0, 1,0, 0,0,0,0,0,1,66, 2, 2,9, 4,3,
            2,15,0, 1,0, 0,0,0,0,0,0, 3, 1,6, 7,18, 0,7
        )
        fun compare(data: ByteArray, label: String) {
            val expected = refRoutesMap(data)
            val actual = FccRouting.decode(data)
            if (expected == null) assertNull("$label should have no routes", actual)
            else assertArrayEquals("$label", expected, actual)
        }
        for (len in 0..table.size) compare(table.copyOf(len), "truncated to $len")
        for (offset in 0 until table.size) {
            val corrupt = table.clone().apply { this[offset] = (this[offset].toInt() xor 0xFF).toByte() }
            compare(corrupt, "byte $offset flipped")
        }
        compare(table, "full table")
        // A table with an invalid index (0 or >7) and unknown type (>31) is ignored entry-wise.
        val odd = table.clone().apply {
            this[21] = 0; this[22] = 9       // index 0 -> ignored
            this[23] = 8; this[24] = 3       // index 8 -> ignored
        }
        compare(odd, "out-of-range entries")
    }

    @Test fun streamScanAcceptsAnyValidRouteTableFrameRegardlessOfSender() {
        val table = byteArrayOf(
            0,0,0,1,0,0, 35,0,
            1,14,0, 1,0, 0,0,0,0,0,1,66, 2, 2,9, 4,3,
            2,15,0, 1,0, 0,0,0,0,0,0, 3, 1,6, 7,18, 0,7
        )
        fun tableFrame(sender: Int, payload: ByteArray = table, seq: Int = 0x4242): ByteArray =
            refBuildFrame(sender, 42, 0, 184, payload, 128, seq)
        val transport = DumlTransport()
        // The link's parser accepts any version in the length/version byte.
        val versionZero = refBuildFrame(3, 42, 0, 184, table, 128, 0x4242, version = 0)
        assertArrayEquals("version 0 table", table, transport.scanRouteTable(versionZero))
        // Any sender index (including indexed senders) and any sequence.
        for (sender in listOf(0x03, 0x86, 0x49, 0xA2)) {
            val stream = ByteArray(7) { 0x11 } + tableFrame(sender)
            assertArrayEquals("sender 0x%02x".format(sender), table, transport.scanRouteTable(stream))
        }
        // Damaged CRC and unrelated responses are ignored.
        val damaged = tableFrame(3).also { it[it.lastIndex] = (it[it.lastIndex] + 1).toByte() }
        assertNull(transport.scanRouteTable(damaged))
        val unrelated = refBuildFrame(3, 42, 7, 25, ByteArray(0), 128, 0x4242)
        assertNull(transport.scanRouteTable(unrelated + tableFrame(3, byteArrayOf(1))))
    }

    @Test fun discoveryInquiryFramesMatchReferenceBytes() {
        val seed = 0x1A00
        val builder = DumlBuilder(seed)
        var seq = seed
        for (dst in listOf(3, 6, 0)) {
            val built = routeInquiry(dst, builder)
            val expected = refBuildFrame(42, dst, 0, 184, ByteArray(0), 64, seq)
            assertArrayEquals("inquiry dst=$dst", expected, built)
            seq = (seq + 1) and 0xFFFF
        }
    }

    @Test fun wlmProbeQueryBytesAndReplyValidationMatchReference() {
        val ports = intArrayOf(7681, 7682, 7683, 7684, 7685, 7690)
        for (port in ports) {
            val expected = byteArrayOf(
                0x21, 0x12, 0xAD.toByte(), 0xDE.toByte(), 0, 0, 7, 14,
                (port and 0xFF).toByte(), ((port shr 8) and 0xFF).toByte(), 0, 0,
                0x34, 0x12, 0x40, 0, 0x0A, 0, 0x51, 0, 0, 0, 0, 0
            )
            assertArrayEquals("query port $port", expected, WlmProbe.query(port))
        }

        fun reply(mode: Int, size: Int = 25): ByteArray {
            val r = ByteArray(64)
            r[0] = 0x21; r[1] = 0x12; r[16] = 0x0A; r[18] = 0x51; r[24] = mode.toByte()
            return r.copyOf(size)
        }
        assertEquals(0, WlmProbe.parseReply(reply(0), 25))
        assertEquals(1, WlmProbe.parseReply(reply(1), 25))
        assertEquals(3, WlmProbe.parseReply(reply(3), 25))
        assertEquals(7, WlmProbe.parseReply(reply(7), 25))
        // Too short or wrong magic -> unreadable (reference rejects below 25 bytes).
        assertNull(WlmProbe.parseReply(reply(0), 24))
        assertNull(WlmProbe.parseReply(reply(0).also { it[0] = 0x20 }, 25))
        assertNull(WlmProbe.parseReply(reply(0).also { it[1] = 0x11 }, 25))
        assertNull(WlmProbe.parseReply(reply(0).also { it[16] = 0x0B }, 25))
        assertNull(WlmProbe.parseReply(reply(0).also { it[18] = 0x50 }, 25))
    }

    @Test fun routingTimingMatchesReferenceCaps() {
        // WLM (datagram): 150/400 capped to 50/150. TCP: 150/400 unchanged.
        for (model in listOf("rc331", "rc520")) {
            val observed = FccRouting.Observations().apply { learn(9, 2) }
            val wlm = observed.result(model, viaWlm = true)
            assertTrue("$model datagram", wlm.datagram)
            assertEquals(50L, wlm.frameDelay)
            assertEquals(150L, wlm.roundDelay)
        }
        for (model in listOf("rm510", "rm700")) {
            val observed = FccRouting.Observations().apply { learn(9, 2) }
            val tcp = observed.result(model, viaWlm = true)
            assertFalse("$model tcp", tcp.datagram)
            assertEquals(150L, tcp.frameDelay)
            assertEquals(400L, tcp.roundDelay)
        }
    }
}

/** Builds the route-table inquiry frame the same way the app does. */
private fun routeInquiry(dst: Int, builder: DumlBuilder): ByteArray =
    builder.buildFrame(DumlFrame(42, 64, 0, 0xb8, dst, ByteArray(0)))
