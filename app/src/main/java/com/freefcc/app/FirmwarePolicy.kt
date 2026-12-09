package com.freefcc.app

/**
 * Pure policy for comparing an aircraft version reply with the known
 * November 2026 transitions, and for deciding whether an FCC attempt should
 * keep trying other local paths.
 *
 * This is deliberately conservative: it only recognizes complete
 * `major.minor.patch.build` replies. A malformed or missing version never
 * blocks an apply and never claims that newer firmware is supported.
 * Unknown versions also do not block anything; they merely avoid the
 * extra retry reserved for the verified breaking transition.
 */
object FirmwarePolicy {

    /** Parsed `major.minor.patch.build` aircraft firmware version. */
    data class Version(
        val major: Int,
        val minor: Int,
        val patch: Int,
        val build: Int
    ) : Comparable<Version> {
        override fun compareTo(other: Version): Int = compareValuesBy(
            this, other,
            { it.major }, { it.minor }, { it.patch }, { it.build }
        )

        /** Normalized textual form used by version parsing in the app. */
        override fun toString(): String = "$major.$minor.$patch.$build"
    }

    /**
     * First aircraft releases in the November 2026 command-exchange change.
     * These aircraft moved beyond the versions that the current local
     * sequences can be assumed to reach.
     */
    val BREAKING_VERSIONS: Map<String, Version> = mapOf(
        "Mavic 4 Pro" to Version(1, 0, 1000, 0),
        "Air 3S" to Version(1, 0, 1900, 0),
        "Mini 5 Pro" to Version(1, 0, 900, 0),
        "Mini 4 Pro" to Version(1, 0, 1200, 0),
        "Avata 360" to Version(1, 0, 900, 0),
        "Neo 2" to Version(1, 0, 900, 0),
        "Lito X1" to Version(1, 0, 600, 0)
    )

    private const val MAVIC_4_PRO = "Mavic 4 Pro"
    private const val AIR_3S = "Air 3S"
    private const val MINI_5_PRO = "Mini 5 Pro"
    private const val MINI_4_PRO = "Mini 4 Pro"
    private const val AVATA_360 = "Avata 360"
    private const val NEO_2 = "Neo 2"
    private const val LITO_X1 = "Lito X1"

    /** Parses the app's normalized firmware version, allowing a missing build component. */
    fun parse(raw: String?): Version? {
        val text = raw?.trim()?.removePrefix("v") ?: return null
        val parts = text.split('.')
        if (parts.size !in 3..4) return null
        val values = parts.map { it.toIntOrNull() ?: return null }
        if (values.any { it < 0 }) return null
        val padded = values + List(4 - values.size) { 0 }
        return Version(padded[0], padded[1], padded[2], padded[3])
    }

    /** Returns the canonical aircraft label when [text] identifies one. */
    fun aircraftLabel(text: String?): String? {
        val normalized = text?.lowercase()?.replace(Regex("[^a-z0-9]"), "") ?: return null
        return when (normalized) {
            "mavic4pro", "mavic4" -> MAVIC_4_PRO
            "air3s" -> AIR_3S
            "mini5pro", "mini5" -> MINI_5_PRO
            "mini4pro", "mini4" -> MINI_4_PRO
            "avata360", "avata" -> AVATA_360
            "neo2" -> NEO_2
            "litox1", "lito" -> LITO_X1
            else -> when {
                normalized.contains("mavic4pro") -> MAVIC_4_PRO
                normalized.contains("air3s") -> AIR_3S
                normalized.contains("mini5pro") -> MINI_5_PRO
                normalized.contains("mini4pro") -> MINI_4_PRO
                normalized.contains("avata360") -> AVATA_360
                normalized.contains("neo2") -> NEO_2
                normalized.contains("litox1") -> LITO_X1
                else -> null
            }
        }
    }

    /**
     * True only when the parsed version is at or beyond that aircraft's first
     * known breaking release. Unknown aircraft or malformed versions return
     * false, so callers can safely fall back to ordinary behavior.
     */
    fun isAtOrBeyondBreakingVersion(aircraftText: String?, firmwareText: String?): Boolean {
        val label = aircraftLabel(aircraftText) ?: return false
        val threshold = BREAKING_VERSIONS[label] ?: return false
        val version = parse(firmwareText) ?: return false
        return version >= threshold
    }

    /** True when either detected build number matches the 2026-11-13 transition era. */
    fun isNewerCommandExchange(aircraftText: String?, firmwareText: String?): Boolean =
        isAtOrBeyondBreakingVersion(aircraftText, firmwareText)

    /**
     * Whether an unverified FCC attempt deserves the alternate-transport
     * retry. This is true for the newer command exchange and, as a safety
     * net, whenever the first attempt produced no usable readback and no
     * accepted acknowledgement while writes succeeded.
     */
    fun shouldRetryAlternateTransport(
        aircraftText: String?,
        firmwareText: String?,
        firstWritesOk: Boolean,
        firstReadback: String?,
        firstAcked: Int
    ): Boolean {
        if (!firstWritesOk) return false
        if (isNewerCommandExchange(aircraftText, firmwareText)) return true
        return firstReadback.isNullOrEmpty() && firstAcked <= 0
    }

    /**
     * User-facing explanation for the newer command exchange. It names the
     * exact aircraft version when available and otherwise stays generic.
     */
    fun newerFirmwareMessage(aircraftText: String?, firmwareText: String?): String {
        val label = aircraftLabel(aircraftText)
        val version = parse(firmwareText)
        val subject = listOfNotNull(label, version?.toString()).joinToString(" ")
        return if (subject.isEmpty()) {
            "This aircraft firmware uses a newer command exchange; local FCC commands may not take effect. Run the FCC diagnostic and attach its report to a bug report."
        } else {
            "$subject uses a newer command exchange; local FCC commands may not take effect. Run the FCC diagnostic and attach its report to a bug report."
        }
    }
}
