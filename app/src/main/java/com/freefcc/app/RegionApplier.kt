package com.freefcc.app

/**
 * Applies a region profile over the DUML proxy (TCP 127.0.0.1) and reports
 * what can honestly be claimed about it.
 *
 * The frames always go over the DUML proxy, exactly like v1.5.x did. The
 * wireless-link datagram endpoint (/duss/mb/0x205) is the 4G module's socket:
 * region frames written there are not acknowledged and are not what the radio
 * reads, so it is never used for the region switch.
 *
 * Verification is best-effort: after writing, the region is read back. A
 * readback that matches upgrades the result to VERIFIED; no readback leaves
 * it at SENT (most controllers do not answer the query, so SENT is the normal
 * successful outcome, the same thing v1.5.x reported as "FCC enabled").
 */
class RegionApplier(private val transport: DumlTransport) {

    data class Result(
        val writesOk: Boolean,
        val acked: Int,
        val rejected: Int,
        val readback: String?,
        val verdict: ApplyVerdict,
        val report: SendReport
    )

    /**
     * Sends [profile] (including its configured rounds) and, if [verify] is
     * set, reads the region back.
     *
     * @param onProgress 0..1 progress for the write phase
     */
    fun apply(
        profile: Profiles.Profile,
        requested: Region,
        verify: Boolean = true,
        onProgress: (Float) -> Unit = {}
    ): Result {
        val report = transport.sendFramesDetailed(
            frames = profile.frames,
            rounds = profile.rounds,
            interFrameDelayMs = profile.interFrameDelay,
            interRoundDelayMs = profile.interRoundDelay,
            readWindowMs = profile.readWindowMs,
            port = profile.port,
            onProgress = onProgress
        )
        val writesOk = report.allWritesOk
        val acked = report.count(AckStatus.ACK_OK)
        val rejected = report.count(AckStatus.ACK_ERROR)
        val readback = if (verify && writesOk) transport.readRegion() else null

        val verdict = ApplyPolicy.decide(
            requested = requested,
            writesOk = writesOk,
            acked = acked,
            rejected = rejected,
            readback = readback
        )
        return Result(writesOk, acked, rejected, readback, verdict, report)
    }
}
