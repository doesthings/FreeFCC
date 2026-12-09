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

    @Test
    fun fccProfile_hasFiveDocumentedFrames() {
        val json = profileText("fcc.json")
        assertEquals(130, intField(json, "sender"))
        assertEquals(32, intField(json, "cmd_type"))
        assertEquals(2, intField(json, "rounds"))
        assertEquals(5, frameHeaders(json).size)
        assertEquals(
            listOf("030100", "000001", auPayload, auPayload, "030100"),
            payloads(json)
        )
    }

    @Test
    fun ceRestoreProfile_matchesFccExceptDePayload() {
        val fcc = profileText("fcc.json")
        val ce = profileText("ce_restore.json")

        assertEquals(130, intField(ce, "sender"))
        assertEquals(32, intField(ce, "cmd_type"))
        assertEquals(2, intField(ce, "rounds"))
        assertEquals(5, frameHeaders(ce).size)
        assertEquals(
            listOf("030100", "000001", dePayload, dePayload, "030100"),
            payloads(ce)
        )

        // Identical except the region-descriptor payload.
        assertEquals(intField(fcc, "sender"), intField(ce, "sender"))
        assertEquals(intField(fcc, "cmd_type"), intField(ce, "cmd_type"))
        assertEquals(intField(fcc, "rounds"), intField(ce, "rounds"))
        assertEquals(frameHeaders(fcc), frameHeaders(ce))

        val fccPayloads = payloads(fcc)
        val cePayloads = payloads(ce)
        assertEquals(fccPayloads.size, cePayloads.size)
        for (i in fccPayloads.indices) {
            if (i == 2 || i == 3) {
                assertEquals(auPayload, fccPayloads[i])
                assertEquals(dePayload, cePayloads[i])
            } else {
                assertEquals("frame $i payload must be identical", fccPayloads[i], cePayloads[i])
            }
        }
    }

    @Test
    fun fccDeepProfile_has21Frames() {
        val json = profileText("fcc_deep.json")
        assertEquals(21, frameHeaders(json).size)
        assertEquals(21, payloads(json).size)
        assertTrue(payloads(json).all { it.isNotEmpty() })
    }
}
