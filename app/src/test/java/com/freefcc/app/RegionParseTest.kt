package com.freefcc.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.pow

/**
 * Covers [ApplyPolicy.parseRegionCode] extraction from reply payloads and
 * pins the shipped region profiles under `assets/profiles/` to their
 * documented frame sequences.
 *
 * Profiles are parsed with regex on the raw text: the unit-test classpath
 * declares JUnit only, and the mockable android.jar stubs must not be
 * relied on for a JSON parser.
 */
class RegionParseTest {

    // ---- parseRegionCode --------------------------------------------------

    private fun ascii(text: String): ByteArray = text.toByteArray(Charsets.US_ASCII)

    @Test
    fun parseRegionCode_auPayload_extractsAu() {
        // 00 'A' 'U' 00, as in the region-descriptor reply.
        assertEquals("AU", ApplyPolicy.parseRegionCode(byteArrayOf(0x00, 0x41, 0x55, 0x00)))
    }

    @Test
    fun parseRegionCode_dePayload_extractsDe() {
        assertEquals("DE", ApplyPolicy.parseRegionCode(byteArrayOf(0x44, 0x45, 0x00, 0x00, 0x44, 0x45)))
    }

    @Test
    fun parseRegionCode_prefersLongestRun() {
        // "DE" (2) vs "USA" (3): the longest run wins.
        assertEquals("USA", ApplyPolicy.parseRegionCode(ascii("DE") + 0x00.toByte() + ascii("USA")))
        assertEquals("USA", ApplyPolicy.parseRegionCode(ascii("USA") + 0x00.toByte() + ascii("DE")))
    }

    @Test
    fun parseRegionCode_tieKeepsFirstRun() {
        assertEquals("DE", ApplyPolicy.parseRegionCode(ascii("DE") + 0x00.toByte() + ascii("AU")))
    }

    @Test
    fun parseRegionCode_nullPayload_isNull() {
        assertNull(ApplyPolicy.parseRegionCode(null))
    }

    @Test
    fun parseRegionCode_emptyPayload_isNull() {
        assertNull(ApplyPolicy.parseRegionCode(ByteArray(0)))
    }

    @Test
    fun parseRegionCode_garbagePayload_isNull() {
        assertNull(ApplyPolicy.parseRegionCode(byteArrayOf(0x00, 0x01, 0x02, 0xFF.toByte(), 0x10)))
    }

    @Test
    fun parseRegionCode_singleLetterRun_isNull() {
        assertNull(ApplyPolicy.parseRegionCode(byteArrayOf(0x41)))
        assertNull(ApplyPolicy.parseRegionCode(ascii("A1B2")))
    }

    @Test
    fun parseRegionCode_lowercase_isNotARegionRun() {
        assertNull(ApplyPolicy.parseRegionCode(ascii("au")))
        assertNull(ApplyPolicy.parseRegionCode(ascii("de")))
    }

    @Test
    fun parseRegionCode_unsupportedRun_isNullAndShorterSupportedRunWins() {
        assertNull(ApplyPolicy.parseRegionCode(ascii("ZZZZ")))
        assertEquals(
            "DE",
            ApplyPolicy.parseRegionCode(ascii("ZZZZ") + 0x00.toByte() + ascii("DE"))
        )
    }

    @Test
    fun parseRegionCode_runLongerThanEight_isDiscarded() {
        // Only runs of length 2..8 qualify, so a 9-letter run is dropped
        // entirely rather than truncated to 8. A shorter supported run
        // elsewhere still wins.
        assertNull(ApplyPolicy.parseRegionCode(ascii("ABCDEFGHI")))
        assertEquals(
            "DE",
            ApplyPolicy.parseRegionCode(ascii("ABCDEFGHI") + 0x00.toByte() + ascii("DE"))
        )
    }

    @Test
    fun parseRegionCode_runBrokenByNonLetter_splitsRuns() {
        // A digit splits the run, and the longest surviving supported run wins.
        assertEquals("AU", ApplyPolicy.parseRegionCode(ascii("AU1DE")))
    }
    @Test
    fun dimTextColor_meetsMinimumContrastOnDarkBackground() {
        val background = 0xFF070A14.toInt()
        val foreground = 0xFF8A94AD.toInt()
        fun luminance(argb: Int): Double {
            fun channel(value: Int): Double {
                val s = value / 255.0
                return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
            }
            val r = channel((argb shr 16) and 0xFF)
            val g = channel((argb shr 8) and 0xFF)
            val b = channel(argb and 0xFF)
            return 0.2126 * r + 0.7152 * g + 0.0722 * b
        }
        val bg = luminance(background)
        val fg = luminance(foreground)
        val ratio = (fg + 0.05) / (bg + 0.05)
        assertTrue("TextDim contrast $ratio must be at least 4.5:1", ratio >= 4.5)
    }

    // ---- region profiles --------------------------------------------------

    private fun profileText(name: String): String {
        val rel = "src/main/assets/profiles/$name"
        val candidates = listOf(
            File(rel),
            File("app/$rel"),
            File("../app/$rel"),
            File(System.getProperty("user.dir"), rel),
            File(System.getProperty("user.dir"), "app/$rel")
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("profile $name not found; tried ${candidates.map { it.absolutePath }}")
        return file.readText()
    }

    private fun intField(json: String, field: String): Int {
        val match = Regex("\"$field\"\\s*:\\s*(-?\\d+)").find(json)
            ?: error("field '$field' not found in profile")
        return match.groupValues[1].toInt()
    }

    private fun payloads(json: String): List<String> =
        Regex("\"p\"\\s*:\\s*\"([0-9A-Fa-f]+)\"").findAll(json).map { it.groupValues[1].uppercase() }.toList()

    private fun frameHeaders(json: String): List<Triple<Int, Int, Int>> =
        Regex("\"s\"\\s*:\\s*(\\d+)\\s*,\\s*\"i\"\\s*:\\s*(\\d+)\\s*,\\s*\"d\"\\s*:\\s*(\\d+)")
            .findAll(json)
            .map { Triple(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].toInt()) }
            .toList()

    private val auPayload = "41550000415500000100"
    private val dePayload = "44450000444500000100"

    /** The v1.5.x 21-frame FCC sequence, which users confirmed on real RC 2 hardware. */
    private val v155FccFrames = listOf(
        Triple(16, 88, 18) to "030100",
        Triple(6, 114, 6) to "00000000000100",
        Triple(3, 249, 3) to "8A237103F401",
        Triple(0, 0, 31) to "000001",
        Triple(0, 50, 111) to "3131000000",
        Triple(3, 175, 3) to "032400000000000000",
        Triple(7, 48, 9) to auPayload,
        Triple(7, 48, 9) to auPayload,
        Triple(9, 39, 9) to "00024800FFFF0200000000",
        Triple(9, 39, 9) to "00026300FFFF0300000000",
        Triple(7, 24, 7) to "FF415500",
        Triple(7, 25, 9) to "C0",
        Triple(3, 249, 146) to "D04AEFFB01",
        Triple(3, 249, 146) to "D04AEFFB00",
        Triple(0, 229, 111) to "323201",
        Triple(3, 249, 3) to "236B820101",
        Triple(3, 249, 3) to "8773E68A01",
        Triple(6, 140, 9) to "000300",
        Triple(6, 140, 9) to "000100",
        Triple(6, 114, 6) to "000000000001FF",
        Triple(16, 88, 18) to "030100"
    )

    private fun frames(json: String): List<Pair<Triple<Int, Int, Int>, String>> =
        frameHeaders(json).zip(payloads(json))

    private val stickLock = Triple(6, 114, 6)
    private val maxHeightWrite = Triple(3, 249, 3) to "8A237103F401"

    @Test
    fun fccProfile_isV155SequenceWithoutStickLockOrMaxHeight() {
        val json = profileText("fcc.json")
        assertEquals(130, intField(json, "sender"))
        assertEquals(32, intField(json, "cmd_type"))
        assertEquals(2, intField(json, "rounds"))
        assertEquals(30, intField(json, "inter_frame_delay_ms"))
        assertEquals(100, intField(json, "inter_round_delay_ms"))
        assertEquals(50, intField(json, "read_window_ms"))

        val expected = v155FccFrames.filter { it.first != stickLock && it != maxHeightWrite }
        assertEquals(18, expected.size)
        assertEquals(expected, frames(json))
    }

    @Test
    fun fccProfile_keepsBothRadioRegionMechanisms() {
        val f = frames(profileText("fcc.json"))
        assertTrue("AU country-code write missing", Triple(7, 48, 9) to auPayload in f)
        assertTrue("force-FCC SDR write missing", Triple(9, 39, 9) to "00024800FFFF0200000000" in f)
    }

    @Test
    fun noProfile_sendsTheRcStickLockCommand() {
        for (name in listOf("fcc.json", "fcc_keepalive.json", "ce_restore.json")) {
            assertTrue(
                "$name must not send 06:72 (RC stick-value lock)",
                frameHeaders(profileText(name)).none { it.first == 6 && it.second == 114 }
            )
        }
    }

    @Test
    fun keepaliveProfile_isRadioOnly() {
        val json = profileText("fcc_keepalive.json")
        assertEquals(130, intField(json, "sender"))
        assertEquals(32, intField(json, "cmd_type"))
        assertEquals(1, intField(json, "rounds"))
        assertEquals(
            listOf(Triple(7, 48, 9) to auPayload, Triple(9, 39, 9) to "00024800FFFF0200000000"),
            frames(json)
        )
        // No flight-controller (cmd set 3) or perception/service-mode (16) writes mid-flight.
        assertTrue(frameHeaders(json).none { it.first == 3 || it.first == 16 })
    }

    @Test
    fun ceRestoreProfile_writesDeForBothBands() {
        val json = profileText("ce_restore.json")
        assertEquals(130, intField(json, "sender"))
        assertEquals(32, intField(json, "cmd_type"))
        assertEquals(
            listOf("030100", "000001", dePayload, dePayload, "030100"),
            payloads(json)
        )
        assertTrue("CE restore must never write the AU code", auPayload !in payloads(json))
    }
}
