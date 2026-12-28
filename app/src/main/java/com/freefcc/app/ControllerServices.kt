package com.freefcc.app

import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Controller service preparation used around radio command sends.
 *
 * Stops the ABC switch and blackbox service, waits briefly for init.svc.abc
 * to report stopped, and restores both afterwards. The guard is shared by
 * the whole process, so nested or overlapping operations hold one
 * begin/end pair and never restore the services early.
 * Best effort; skipped on rm510.
 */
internal class ControllerServices(
    private val device: String,
    private val setProp: (String, String) -> Unit = ::shellSetProp,
    private val getProp: (String) -> String? = ::shellGetProp,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) }
) {
    @Synchronized
    fun begin() {
        if (device == "rm510") return
        if (depth.getAndIncrement() > 0) return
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
        if (depth.get() <= 0) return
        if (depth.decrementAndGet() > 0) return
        setProp(SWITCH_ABC, "1")
        setProp(BLACKBOX, "1")
    }

    internal val activeDepth: Int @Synchronized get() = depth.get()

    companion object {
        const val SWITCH_ABC = "sys.dji.switch_abc"
        const val BLACKBOX = "dji.blackbox_service"
        const val ABC_SERVICE = "init.svc.abc"
        internal const val WAIT_MS = 600L
        internal const val POLL_MS = 60L

        /** Process-wide begin/end nesting depth. */
        private val depth = AtomicInteger(0)

        internal fun shellSetProp(name: String, value: String) {
            runShell("setprop $name $value")
        }

        internal fun shellGetProp(name: String): String? = runShell("getprop $name")

        private fun runShell(command: String): String? = try {
            val process = ProcessBuilder("/system/bin/sh", "-c", command)
                .redirectErrorStream(true)
                .start()
            try {
                // Drain the output before waiting so a full pipe cannot stall
                // setprop/getprop. Property failures are best effort.
                val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
                if (process.waitFor(1, TimeUnit.SECONDS) && process.exitValue() == 0) {
                    output.ifEmpty { null }
                } else null
            } finally {
                process.destroy()
            }
        } catch (_: Exception) {
            null
        }
    }
}
