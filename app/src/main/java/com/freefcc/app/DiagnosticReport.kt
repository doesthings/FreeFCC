package com.freefcc.app

/**
 * Formats the FCC diagnostic as plain text that users can copy into a
 * GitHub issue. Pure function — no Android or I/O dependencies — so it is
 * unit-tested directly.
 *
 * The goal is to compare a working firmware (e.g. aircraft 01.00.0800) with
 * a broken one (01.00.0900) frame by frame: which frames get an ACK, which
 * are rejected and with what result code, and which get nothing back.
 */
object DiagnosticReport {

    fun format(
        appVersion: String,
        controllerModel: String,
        port: Int,
        aircraftSerial: String,
        timestamp: String,
        versions: List<Pair<String, String>>,
        report: SendReport
    ): String {
        val sb = StringBuilder()
        sb.appendLine("FreeFCC FCC diagnostic")
        sb.appendLine("App: v$appVersion | Time: $timestamp")
        sb.appendLine("Controller: ${controllerModel.ifEmpty { "unknown" }} | DUML port: ${if (port > 0) port else "?"}")
        sb.appendLine("Aircraft S/N: ${maskSerial(aircraftSerial)}")
        for ((label, value) in versions) {
            sb.appendLine("$label: $value")
        }
        sb.appendLine(report.summary())
        sb.appendLine()
        sb.appendLine(" #  set id  dst  status        ret  bytes")
        for (a in report.acks) {
            sb.append("%2d  %02x  %02x  %02x   %-12s  %-3s  ".format(
                a.index + 1, a.cmdSet, a.cmdId, a.dst, a.status.name,
                a.retCode?.let { "%02x".format(it) } ?: "-"
            ))
            // UNMATCHED bytes are raw proxy traffic (possibly telemetry that
            // carries the aircraft serial) — show the 11-byte frame header only.
            sb.appendLine(toHex(a.bytes, if (a.status == AckStatus.UNMATCHED) 11 else 32))
        }
        return sb.toString().trimEnd()
    }

    /**
     * Keeps the first 4 and last 2 characters of a long serial so reports can
     * be posted publicly. Short (model-code) serials are masked down to their
     * last 2 characters instead of being printed in full.
     */
    fun maskSerial(serial: String): String = when {
        serial.isEmpty() -> "not detected"
        serial.length <= 2 -> "*".repeat(serial.length)
        serial.length <= 6 -> "*".repeat(serial.length - 2) + serial.takeLast(2)
        else -> serial.take(4) + "*".repeat(serial.length - 6) + serial.takeLast(2)
    }

    /**
     * Formats a DJI firmware version uint32 the way DJI prints it in DJI Fly
     * and release notes: AA.BB.CCDD, e.g. 0x01000900 -> "01.00.0900".
     */
    fun formatDjiVersion(version: Long): String {
        val a = (version shr 24) and 0xFF
        val b = (version shr 16) and 0xFF
        val c = (version shr 8) and 0xFF
        val d = version and 0xFF
        return String.format(java.util.Locale.US, "%02d.%02d.%02d%02d", a, b, c, d)
    }

    /** Hex dump of up to [max] bytes; "…" marks truncation. */
    fun toHex(bytes: ByteArray, max: Int): String {
        if (bytes.isEmpty()) return ""
        val shown = bytes.take(max).joinToString(" ") { "%02x".format(it) }
        return if (bytes.size > max) "$shown …" else shown
    }
}
