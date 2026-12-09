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
    private val nextToken = java.util.concurrent.atomic.AtomicLong(0)
    private val tokenHolder = java.util.concurrent.atomic.AtomicLong(0)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /**
     * Claims the lock for one operation. Returns false if another is already
     * running.
     *
     * @param silent keepalive ticks pass true: they take the lock but do not
     *   raise [busy], so background writes never disable the UI's buttons.
     */
    /**
     * Claims the lock for one operation. Returns a token only if it was
     * acquired; the token must be handed back to [end] so another caller
     * cannot release a silent holder's lock by mistake.
     */
    fun tryBeginToken(silent: Boolean = false): Long? {
        if (!mutex.tryLock()) return null
        val token = nextToken.incrementAndGet()
        tokenHolder.set(token)
        held.set(true)
        if (!silent) _busy.value = true
        return token
    }

    /**
     * Claims the lock for one operation. Returns a token only if it was
     * acquired; the token must be handed back to [end] so another caller
     * cannot release a silent holder's lock by mistake.
     */
    fun tryBegin(silent: Boolean = false): Boolean = tryBeginToken(silent) != null

    /**
     * Like [tryBeginToken], but waits up to [timeoutMs] for a running operation
     * to finish. Used by user-initiated work that must not fail just because a
     * background tick happened to be in flight.
     */
    fun tryBeginWithinToken(timeoutMs: Long, silent: Boolean = false): Long? {
        val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(0)
        while (true) {
            tryBeginToken(silent)?.let { return it }
            if (System.currentTimeMillis() >= deadline) return null
            try {
                Thread.sleep(25)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            }
        }
    }

    fun tryBeginWithin(timeoutMs: Long, silent: Boolean = false): Boolean =
        tryBeginWithinToken(timeoutMs, silent) != null

    /** Releases the lock. Must run in a finally block covering every exit path. */
    fun end() {
        if (!held.get()) return
        tokenHolder.set(0L)
        held.set(false)
        _busy.value = false
        mutex.unlock()
    }

    /**
     * Releases the lock only when [token] is the current holder.
     *
     * This overload exists so the keepalive service can prove it still owns
     * the lock it acquired silently. The tokenless [end] is kept for the
     * view-model's single-owner paths and remains a no-op for anyone else.
     */
    fun end(token: Long) {
        if (tokenHolder.get() != token) return
        tokenHolder.set(0L)
        held.set(false)
        _busy.value = false
        mutex.unlock()
    }
}
