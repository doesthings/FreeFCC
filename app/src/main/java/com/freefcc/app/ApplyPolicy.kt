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

    /** Frames were written and acknowledged, but nothing could be read back. */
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
 * [ApplyOutcome.VERIFIED] needs a readback — a successful socket write or an
 * acknowledged frame is [ApplyOutcome.SENT], never "active".
 */
object ApplyPolicy {

    /** Country codes that describe the CE regulatory region. */
    private val CE_REGION_CODES = setOf(
        "DE", "CE", "AT", "BE", "BG", "HR", "CY", "CZ", "DK", "EE", "ES", "FI",
        "FR", "GR", "HU", "IE", "IS", "IT", "LI", "LT", "LU", "LV", "MT", "NL",
        "NO", "PL", "PT", "RO", "SE", "SI", "SK", "CH"
    )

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
            val looksEuropean = isEurope(readback)
            val matches = if (requested == Region.CE) looksEuropean else !looksEuropean
            return if (matches) {
                ApplyVerdict(ApplyOutcome.VERIFIED, "region confirmed: $readback")
            } else {
                ApplyVerdict(ApplyOutcome.MISMATCH, "region still reads $readback")
            }
        }
        return when {
            rejected > 0 -> ApplyVerdict(ApplyOutcome.SENT, "$rejected frame(s) rejected, region not readable")
            acked > 0 -> ApplyVerdict(ApplyOutcome.SENT, "frames accepted, region not readable")
            else -> ApplyVerdict(ApplyOutcome.SENT, "frames written, nothing acknowledged, region not readable")
        }
    }

    fun isEurope(regionCode: String): Boolean =
        regionCode.trim().uppercase() in CE_REGION_CODES

    /**
     * Controllers that reach the radio through the DUML proxy on TCP; every
     * other device is tried through the wireless-link datagram endpoint first.
     * A wrong guess costs one fallback attempt, never a failed apply.
     */
    fun regionPathFor(device: String): RegionApplier.Path =
        if (device.equals("rm510", true) || device.equals("rm700", true)) {
            RegionApplier.Path.TCP
        } else {
            RegionApplier.Path.WLM
        }

    /**
     * Extracts a region code from a reply payload: the longest run of 2–8
     * upper-case letters, which is how the radio reports a country/region.
     * Returns null when the payload carries no such run.
     */
    fun parseRegionCode(payload: ByteArray?): String? {
        if (payload == null) return null
        var best = ""
        val run = StringBuilder()
        fun flush() {
            if (run.length in 2..8 && run.length > best.length) best = run.toString()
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
