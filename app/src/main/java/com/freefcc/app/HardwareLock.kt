package com.freefcc.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex

/**
 * Process-wide serialization for every controller-/aircraft-facing DUML write.
 *
 * [FccViewModel] (UI-triggered operations) and [FccKeepaliveService] (background
 * re-apply loop) are separate Android components with no shared instance, so the
 * lock lives here as a singleton both can reach. [busy] mirrors user-facing
 * operations only, so the UI reflects work the user started without flickering
 * on every background keepalive tick.
 */
object HardwareLock {

    private val mutex = Mutex()
    private val _busy = MutableStateFlow(false)
    private val held = java.util.concurrent.atomic.AtomicBoolean(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /**
     * Claims the lock for one operation. Returns false if another is already
     * running.
     *
     * @param silent keepalive ticks pass true: they take the lock but do not
     *   raise [busy], so background writes never disable the UI's buttons.
     */
    fun tryBegin(silent: Boolean = false): Boolean {
        if (!mutex.tryLock()) return false
        held.set(true)
        if (!silent) _busy.value = true
        return true
    }

    /**
     * Like [tryBegin], but waits up to [timeoutMs] for a running operation to
     * finish. Used by user-initiated work that must not fail just because a
     * background tick happened to be in flight.
     */
    fun tryBeginWithin(timeoutMs: Long, silent: Boolean = false): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            if (tryBegin(silent)) return true
            if (System.currentTimeMillis() >= deadline) return false
            try {
                Thread.sleep(25)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
    }

    /** Releases the lock. Must run in a finally block covering every exit path.
     *  No-op (with a log) if the caller does not own the lock — prevents
     *  [IllegalMonitorStateException] from a stray end() call. */
    fun end() {
        if (!held.get()) return
        held.set(false)
        _busy.value = false
        mutex.unlock()
    }
}
