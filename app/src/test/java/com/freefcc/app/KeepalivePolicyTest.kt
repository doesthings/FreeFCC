package com.freefcc.app

import org.junit.Assert.assertEquals
import org.junit.Test

class KeepalivePolicyTest {

    private val nothing = KeepalivePolicy.Action.NOTHING
    private val resend = KeepalivePolicy.Action.RESEND

    @Test
    fun fccReadback_doesNothing() {
        for (tick in 0L..5L) {
            assertEquals(nothing, KeepalivePolicy.decide("AU", tick))
            assertEquals(nothing, KeepalivePolicy.decide("us", tick))
        }
    }

    @Test
    fun ceReadback_resendsEveryTick() {
        for (tick in 0L..5L) {
            assertEquals(resend, KeepalivePolicy.decide("DE", tick))
            assertEquals(resend, KeepalivePolicy.decide(" fr ", tick))
        }
    }

    @Test
    fun noReadback_resendsOnEveryNthTickOnly() {
        val actions = (0L until 6L).map { KeepalivePolicy.decide(null, it) }
        assertEquals(listOf(resend, nothing, resend, nothing, resend, nothing), actions)
        assertEquals(resend, KeepalivePolicy.decide("", 0))
    }

    @Test
    fun unrecognisedReadback_isTreatedLikeNoReadback() {
        assertEquals(resend, KeepalivePolicy.decide("ZZ", 0))
        assertEquals(nothing, KeepalivePolicy.decide("ZZ", 1))
    }
}
