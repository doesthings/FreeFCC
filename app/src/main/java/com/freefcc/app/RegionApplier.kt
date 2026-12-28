package com.freefcc.app

/**
 * Applies one profile on its selected link. Never retry a partial write on a
 * different link. Only a matching region readback can verify the result.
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
            datagram = profile.routing.datagram,
            routeFrames = true,
            onProgress = onProgress
        )
        val writesOk = report.allWritesOk
        val acked = report.count(AckStatus.ACK_OK)
        val rejected = report.count(AckStatus.ACK_ERROR)
        val readback = if (verify && writesOk) transport.readRegion(routing = profile.routing) else null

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
