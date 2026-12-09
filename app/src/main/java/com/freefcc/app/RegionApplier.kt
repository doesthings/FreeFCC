package com.freefcc.app

/**
 * Applies a region profile and reports what can honestly be claimed about it.
 *
 * Two transports can carry the region switch: the controller's wireless-link
 * datagram endpoint, and the DUML proxy on TCP 127.0.0.1. Which one a
 * controller expects depends on the hardware, so the app tries the expected
 * path first and falls back to the other one instead of failing outright.
 *
 * Verification, when available at all, comes from reading the region back
 * ([ApplyPolicy.decide]); the write result alone is never promoted to
 * "active".
 */
class RegionApplier(
    private val transport: DumlTransport,
    private val device: String
) {

    /** Which transport actually carried the frames. */
    enum class Path { WLM, TCP }

    data class Result(
        val path: Path,
        val writesOk: Boolean,
        val acked: Int,
        val rejected: Int,
        val readback: String?,
        val verdict: ApplyVerdict
    )

    /**
     * Sends [profile] once (including its configured rounds) and reads the
     * region back.
     *
     * @param onProgress 0..1 progress for the write phase
     */
    fun apply(
        profile: Profiles.Profile,
        requested: Region,
        verify: Boolean = true,
        onProgress: (Float) -> Unit = {}
    ): Result {
        var path = preferredPath()
        var writesOk: Boolean
        var acked = 0
        var rejected = 0

        if (path == Path.WLM) {
            writesOk = transport.sendFramesWlm(profile.frames, profile.interFrameDelay, profile.rounds, onProgress)
            if (!writesOk) {
                // No wireless-link endpoint: fall back to the DUML proxy.
                val report = transport.sendFramesDetailed(
                    frames = profile.frames,
                    rounds = profile.rounds,
                    interFrameDelayMs = profile.interFrameDelay,
                    interRoundDelayMs = profile.interRoundDelay,
                    readWindowMs = profile.readWindowMs,
                    port = profile.port,
                    onProgress = onProgress
                )
                path = Path.TCP
                writesOk = report.allWritesOk
                acked = report.count(AckStatus.ACK_OK)
                rejected = report.count(AckStatus.ACK_ERROR)
            }
        } else {
            val report = transport.sendFramesDetailed(
                frames = profile.frames,
                rounds = profile.rounds,
                interFrameDelayMs = profile.interFrameDelay,
                interRoundDelayMs = profile.interRoundDelay,
                readWindowMs = profile.readWindowMs,
                port = profile.port,
                onProgress = onProgress
            )
            writesOk = report.allWritesOk
            acked = report.count(AckStatus.ACK_OK)
            rejected = report.count(AckStatus.ACK_ERROR)
            if (!writesOk) {
                writesOk = transport.sendFramesWlm(profile.frames, profile.interFrameDelay, profile.rounds, onProgress)
                path = Path.WLM
                acked = 0
                rejected = 0
            }
        }

        var readback = if (verify && writesOk) transport.readRegion() else null

        // A datagram write succeeding proves only that the local endpoint
        // accepted the bytes. If the preferred wireless-link path cannot be
        // read back, retry once over the DUML proxy before reporting SENT.
        if (path == Path.WLM && verify && writesOk && readback == null) {
            val report = transport.sendFramesDetailed(
                frames = profile.frames,
                rounds = profile.rounds,
                interFrameDelayMs = profile.interFrameDelay,
                interRoundDelayMs = profile.interRoundDelay,
                readWindowMs = profile.readWindowMs,
                port = profile.port
            )
            if (report.allWritesOk) {
                path = Path.TCP
                acked = report.count(AckStatus.ACK_OK)
                rejected = report.count(AckStatus.ACK_ERROR)
                val tcpReadback = transport.readRegion()
                if (tcpReadback != null) readback = tcpReadback
            }
        }

        val verdict = ApplyPolicy.decide(
            requested = requested,
            writesOk = writesOk,
            acked = acked,
            rejected = rejected,
            readback = readback
        )
        return Result(path, writesOk, acked, rejected, readback, verdict)
    }

    /** Reads the region without writing anything. */
    fun readback(): String? = transport.readRegion()

    private fun preferredPath(): Path = ApplyPolicy.regionPathFor(device)
}
