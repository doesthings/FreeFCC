package com.freefcc.app

/**
 * Decides what one keepalive tick does. Pure, so it is unit-tested without
 * hardware.
 *
 * Read-first: the keepalive does not blindly re-send commands to the radio
 * every tick. It reads the region and only writes when that is useful:
 *
 *  - region reads FCC (any recognised non-European code) → do nothing;
 *  - region reads CE (DJI Fly or a reconnect reset it)    → re-send now;
 *  - region cannot be read (many controllers never answer the query)
 *    → re-send every [BLIND_EVERY_N_TICKS] ticks so a reset cannot last long.
 */
object KeepalivePolicy {

    /** Milliseconds between keepalive ticks. */
    const val TICK_MS = 5_000L

    /** Without a readback, re-send on every Nth tick (every 10 s). */
    const val BLIND_EVERY_N_TICKS = 2

    enum class Action { NOTHING, RESEND }

    /**
     * @param readback region code read from the radio, or null if it did not answer
     * @param tick     0-based tick counter since the keepalive started
     */
    fun decide(readback: String?, tick: Long): Action {
        if (!readback.isNullOrBlank()) {
            val code = readback.trim().uppercase()
            if (!ApplyPolicy.isSupportedRegionCode(code)) return blind(tick)
            return if (ApplyPolicy.isEurope(code)) Action.RESEND else Action.NOTHING
        }
        return blind(tick)
    }

    private fun blind(tick: Long): Action =
        if (tick % BLIND_EVERY_N_TICKS == 0L) Action.RESEND else Action.NOTHING
}
