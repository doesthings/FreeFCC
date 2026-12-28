package com.freefcc.app

import java.util.concurrent.TimeUnit

/**
 * Controller service preparation used around radio command sends.
 *
 * Stops the ABC switch and blackbox service, waits briefly for init.svc.abc
 * to report stopped, and restores both afterwards. Nested calls share one
 * begin/end pair so an inner operation does not restore the services early.
 * Best effort; skipped on rm510.
 */
internal class ControllerServices(
    private val device: String,
    private val setProp: (String, String) -> Unit = ::shellSetProp,
    private val getProp: (String) -> String? = ::shellGetProp,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) }
) {
    private var depth = 0

    @Synchronized
    fun begin() {
        if (device == "rm510") return
        if (depth++ > 0) return
        setProp(SWITCH_ABC, "0")
        setProp(BLACKBOX, "0")
        var waited = 0L
        while (waited < WAIT_MS && getProp(ABC_SERVICE) != "stopped") {
            sleep(POLL_MS)
            waited += POLL_MS
        }
    }

    @Synchronized
    fun end() {
        if (device == "rm510") return
        if (depth <= 0) return
        depth--
        if (depth > 0) return
        setProp(SWITCH_ABC, "1")
        setProp(BLACKBOX, "1")
    }

    internal val activeDepth: Int @Synchronized get() = depth

    companion object {
        const val SWITCH_ABC = "sys.dji.switch_abc"
        const val BLACKBOX = "dji.blackbox_service"
        const val ABC_SERVICE = "init.svc.abc"
        internal const val WAIT_MS = 600L
        internal const val POLL_MS = 60L

        internal fun shellSetProp(name: String, value: String) {
            runShell("setprop $name $value")
        }

        internal fun shellGetProp(name: String): String? = runShell("getprop $name")

        private fun runShell(command: String): String? = try {
            val process = ProcessBuilder("/system/bin/sh", "-c", command)
                .redirectErrorStream(true)
                .start()
            try {
                if (process.waitFor(1, TimeUnit.SECONDS) && process.exitValue() == 0) {
                    process.inputStream.bufferedReader().use { it.readText() }.trim().ifEmpty { null }
                } else null
            } finally {
                process.destroy()
            }
        } catch (_: Exception) {
            null
        }
    }
}
