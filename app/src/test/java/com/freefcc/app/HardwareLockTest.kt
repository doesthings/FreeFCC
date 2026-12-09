package com.freefcc.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Covers HardwareLock's mutual exclusion — the guarantee S-006 relies on to stop
 * FccKeepaliveService writing DUML frames while FccViewModel holds the lock (or
 * vice versa). The held lock is only released after the concurrent tryBegin()
 * attempt has actually run, via CountDownLatch, so "exactly one wins" can't pass
 * by accident from a lock that was already free by the time the second call ran.
 */
class HardwareLockTest {

    @Test
    fun secondTryBeginFailsWhileFirstHoldsTheLock() {
        val firstAcquired = HardwareLock.tryBegin()
        try {
            assertTrue("lock must be free at test start", firstAcquired)
            assertTrue(HardwareLock.busy.value)

            val secondAttempted = CountDownLatch(1)
            val secondResult = AtomicBoolean(true)

            val secondThread = Thread {
                secondResult.set(HardwareLock.tryBegin())
                secondAttempted.countDown()
            }
            secondThread.start()

            assertTrue(
                "second thread's tryBegin() never ran",
                secondAttempted.await(5, TimeUnit.SECONDS)
            )
            secondThread.join(5000)

            assertFalse("second tryBegin() must fail while the first op still holds the lock", secondResult.get())
        } finally {
            // Only release what this test actually acquired — never unlock on behalf
            // of another op, and never leak the lock into later tests on assertion failure.
            if (firstAcquired) HardwareLock.end()
        }
        assertFalse(HardwareLock.busy.value)

        val reacquired = HardwareLock.tryBegin()
        try {
            assertTrue("lock must be free again after end()", reacquired)
        } finally {
            if (reacquired) HardwareLock.end()
        }
    }

    @Test
    fun tokenlessEndCannotReleaseAnotherHoldersSilentLock() {
        val token = HardwareLock.tryBeginToken(silent = true)
        try {
            org.junit.Assert.assertNotNull(token)
            org.junit.Assert.assertFalse(HardwareLock.busy.value)

            // A stray tokenless end (for example from a mis-timed UI finally)
            // must not unlock the background holder or raise/lower busy.
            HardwareLock.end()
            org.junit.Assert.assertFalse("silent holder must not raise busy", HardwareLock.busy.value)

            val competitor = Thread {
                org.junit.Assert.assertNull(HardwareLock.tryBeginToken(silent = true))
            }
            competitor.start()
            competitor.join(5000)
        } finally {
            if (token != null) HardwareLock.end(token)
        }
        org.junit.Assert.assertFalse(HardwareLock.busy.value)
    }
}
