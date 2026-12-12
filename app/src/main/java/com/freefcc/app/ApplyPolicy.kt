package com.freefcc.app

/** The region descriptor this app can write. */
enum class Region {
    /** Outside-CE descriptor ("AU" in both band slots). */
    FCC,

    /** CE descriptor ("DE" in both band slots). */
    CE
}

/** What the app can honestly say after an apply attempt. */
enum class ApplyOutcome {
    /** The radio reported the requested region after the write. */
    VERIFIED,

    /**
     * Every frame was written to the controller, but the region could not be
     * read back. This is the normal success result: most controllers do not
     * answer the region query, and it is exactly what v1.5.x reported as
     * "FCC enabled".
     */
    SENT,

    /** Frames were written, but the readback still shows the other region. */
    MISMATCH,

    /** Not a single frame could be written to the controller. */
    FAILED
}

data class ApplyVerdict(val outcome: ApplyOutcome, val detail: String)

/**
 * Decides what the app may claim after attempting a region switch.
 *
 * Pure: every input is data the transport already produced, so the whole
 * decision is unit-testable without hardware. The rule that matters is that
 * [ApplyOutcome.VERIFIED] needs a readback that matches the requested
 * descriptor — a successful socket write, an acknowledged frame, or a
 * readback from an unrelated regulatory region is [ApplyOutcome.SENT],
 * never "active".
 */
object ApplyPolicy {

    /** Country codes that describe the CE regulatory region. */
    private val CE_REGION_CODES = setOf(
        "DE", "CE", "AT", "BE", "BG", "HR", "CY", "CZ", "DK", "EE", "ES", "FI",
        "FR", "GB", "UK", "GR", "HU", "IE", "IS", "IT", "LI", "LT", "LU", "LV",
        "MT", "NL", "NO", "PL", "PT", "RO", "SE", "SI", "SK", "CH"
    )

    /**
     * Country codes that describe an FCC-style region. The FCC profile writes
     * the AU descriptor; US/CA/NZ use the same power framework. A readback of
     * any other non-European code (JP, CN, KR, RU, …) is its own regulatory
     * region and is NOT evidence that FCC mode was applied.
     */
    private val FCC_REGION_CODES = setOf("AU", "NZ", "US", "USA", "CA")

    /**
     * Region codes this app can interpret. A reply outside this set must not
     * be silently classified as FCC merely because it is not European.
     */
    private val SUPPORTED_REGION_CODES = CE_REGION_CODES + setOf(
        "AU", "NZ", "US", "CA", "MX", "BR", "AR", "CL", "CO", "PE", "JP", "KR",
        "CN", "TW", "HK", "SG", "MY", "TH", "VN", "ID", "PH", "IN", "PK", "BD",
        "LK", "NP", "ZA", "NG", "KE", "EG", "MA", "DZ", "TN", "IL", "AE", "SA",
        "QA", "KW", "OM", "JO", "LB", "TR", "RU", "UA", "KZ", "UZ", "AZ", "GE",
        "USA"
    )

    internal fun isSupportedRegionCode(code: String): Boolean =
        code.length in 2..8 && code.uppercase() in SUPPORTED_REGION_CODES

    /**
     * @param requested region the user asked for
     * @param writesOk  true only if every frame write succeeded
     * @param acked     frames that came back with a success result code
     * @param rejected  frames that came back with an error result code
     * @param readback  region code read back from the radio, or null if unreadable
     */
    fun decide(
        requested: Region,
        writesOk: Boolean,
        acked: Int,
        rejected: Int,
        readback: String?
    ): ApplyVerdict {
        if (!writesOk) {
            return ApplyVerdict(ApplyOutcome.FAILED, "no frame could be written — check the drone link")
        }
        if (!readback.isNullOrEmpty()) {
            val code = readback.trim().uppercase()
            if (!isSupportedRegionCode(code)) {
                return ApplyVerdict(
                    ApplyOutcome.SENT,
                    "unrecognized region code '$code'; region not confirmed"
                )
            }
            val looksEuropean = isEurope(code)
            val looksFcc = isFccRegion(code)
            val matches = when (requested) {
                Region.CE -> looksEuropean
                Region.FCC -> looksFcc
            }
            return when {
                matches -> ApplyVerdict(ApplyOutcome.VERIFIED, "region confirmed: $code")
                // A recognised code from another regulatory region (KR, JP,
                // CN, …) is not evidence for either requested descriptor.
                !looksEuropean && !looksFcc -> ApplyVerdict(
                    ApplyOutcome.SENT,
                    "region reads $code; that is neither CE nor FCC — not confirmed"
                )
                else -> ApplyVerdict(ApplyOutcome.MISMATCH, "region still reads $code")
            }
        }
        return when {
            rejected > 0 -> ApplyVerdict(ApplyOutcome.SENT, "all frames written, $rejected rejected by the target")
            acked > 0 -> ApplyVerdict(ApplyOutcome.SENT, "all frames written, $acked acknowledged")
            else -> ApplyVerdict(ApplyOutcome.SENT, "all frames written")
        }
    }

    fun isEurope(regionCode: String): Boolean =
        regionCode.trim().uppercase() in CE_REGION_CODES

    /** True only for country codes that use an FCC-style power framework. */
    fun isFccRegion(regionCode: String): Boolean =
        regionCode.trim().uppercase() in FCC_REGION_CODES

    private fun isSupportedParsedCode(code: String): Boolean =
        code.length in 2..8 && code in SUPPORTED_REGION_CODES
    /**
     * Extracts a supported region code from a reply payload: the longest
     * 2–8 upper-case-letter run that names a known region. Unsupported letter
     * runs are ignored rather than guessed at.
     */
    fun parseRegionCode(payload: ByteArray?): String? {
        if (payload == null) return null
        var best = ""
        val run = StringBuilder()
        fun flush() {
            val candidate = run.toString()
            if (isSupportedParsedCode(candidate) && candidate.length > best.length) {
                best = candidate
            }
            run.setLength(0)
        }
        for (byte in payload) {
            val c = byte.toInt() and 0xFF
            if (c in 'A'.code..'Z'.code) {
                run.append(c.toChar())
            } else {
                flush()
            }
        }
        flush()
        return best.ifEmpty { null }
    }

    /**
     * Streaming link-mode label for the 4G card. Deliberately conservative:
     * only a HYBRID reply from the radio is reported as active.
     */
    fun describeLinkMode(mode: WlmProbe.LinkMode): String = when (mode) {
        WlmProbe.LinkMode.HYBRID -> "4G link active (HYBRID)"
        WlmProbe.LinkMode.SDR -> "No 4G link (SDR)"
        WlmProbe.LinkMode.TRANSITIONAL -> "4G link starting"
        WlmProbe.LinkMode.UNKNOWN -> "4G link state unavailable"
    }
}
