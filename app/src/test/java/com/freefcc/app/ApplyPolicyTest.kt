package com.freefcc.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the pure decision helpers in [ApplyPolicy]: what outcome an apply
 * attempt may honestly claim ([ApplyPolicy.decide]), the European-region
 * check, the transport-path guess per controller, and the link-mode label.
 */
class ApplyPolicyTest {

    // ---- decide: FAILED ---------------------------------------------------

    @Test
    fun decide_writesFailed_isFailed() {
        val verdict = ApplyPolicy.decide(Region.FCC, writesOk = false, acked = 0, rejected = 0, readback = null)
        assertEquals(ApplyOutcome.FAILED, verdict.outcome)
    }

    @Test
    fun decide_writesFailed_isFailedEvenWhenReadbackMatches() {
        // A failed write dominates: a matching readback cannot promote it,
        // the region may simply already have been set before this attempt.
        val verdict = ApplyPolicy.decide(Region.FCC, writesOk = false, acked = 3, rejected = 0, readback = "AU")
        assertEquals(ApplyOutcome.FAILED, verdict.outcome)
    }

    // ---- decide: VERIFIED -------------------------------------------------

    @Test
    fun decide_fccRequested_auReadback_isVerified() {
        val verdict = ApplyPolicy.decide(Region.FCC, writesOk = true, acked = 5, rejected = 0, readback = "AU")
        assertEquals(ApplyOutcome.VERIFIED, verdict.outcome)
    }

    @Test
    fun decide_ceRequested_deReadback_isVerified() {
        val verdict = ApplyPolicy.decide(Region.CE, writesOk = true, acked = 5, rejected = 0, readback = "DE")
        assertEquals(ApplyOutcome.VERIFIED, verdict.outcome)
    }

    @Test
    fun decide_ceRequested_otherEuropeanReadback_isVerified() {
        val verdict = ApplyPolicy.decide(Region.CE, writesOk = true, acked = 5, rejected = 0, readback = "FR")
        assertEquals(ApplyOutcome.VERIFIED, verdict.outcome)
    }

    @Test
    fun decide_fccRequested_fccStyleReadback_isVerified() {
        for (code in listOf("AU", "NZ", "US", "USA", "CA")) {
            assertEquals(
                "FCC readback '$code' should verify",
                ApplyOutcome.VERIFIED,
                ApplyPolicy.decide(Region.FCC, true, 5, 0, code).outcome
            )
        }
    }

    @Test
    fun decide_fccRequested_otherRegulatoryRegion_isSentNotVerified() {
        // JP/KR/CN/RU have their own power limits. They are not FCC evidence.
        for (code in listOf("JP", "KR", "CN", "RU", "IL", "IN")) {
            val verdict = ApplyPolicy.decide(Region.FCC, true, 5, 0, code)
            assertEquals("$code must not verify as FCC", ApplyOutcome.SENT, verdict.outcome)
            assertTrue("$code detail must say not confirmed", verdict.detail.contains("not confirmed"))
        }
    }

    @Test
    fun decide_verifiedEvenWhenFramesRejected_butReadbackMatches() {
        // Readback is the evidence; ack counts do not demote a confirmed region.
        val verdict = ApplyPolicy.decide(Region.FCC, writesOk = true, acked = 0, rejected = 2, readback = "AU")
        assertEquals(ApplyOutcome.VERIFIED, verdict.outcome)
    }

    // ---- decide: MISMATCH -------------------------------------------------

    @Test
    fun decide_fccRequested_europeanReadback_isMismatch() {
        val verdict = ApplyPolicy.decide(Region.FCC, writesOk = true, acked = 5, rejected = 0, readback = "DE")
        assertEquals(ApplyOutcome.MISMATCH, verdict.outcome)
    }

    @Test
    fun decide_ceRequested_nonEuropeanReadback_isMismatch() {
        val verdict = ApplyPolicy.decide(Region.CE, writesOk = true, acked = 5, rejected = 0, readback = "AU")
        assertEquals(ApplyOutcome.MISMATCH, verdict.outcome)
    }

    @Test
    fun decide_ceRequested_otherRegulatoryRegion_isSentNotVerified() {
        val verdict = ApplyPolicy.decide(Region.CE, true, 5, 0, "JP")
        assertEquals(ApplyOutcome.SENT, verdict.outcome)
        assertTrue(verdict.detail.contains("not confirmed"))
    }

    // ---- decide: SENT -----------------------------------------------------

    @Test
    fun decide_noReadback_acked_isSent() {
        val verdict = ApplyPolicy.decide(Region.FCC, writesOk = true, acked = 5, rejected = 0, readback = null)
        assertEquals(ApplyOutcome.SENT, verdict.outcome)
    }

    @Test
    fun decide_emptyReadback_acked_isSent() {
        val verdict = ApplyPolicy.decide(Region.FCC, writesOk = true, acked = 5, rejected = 0, readback = "")
        assertEquals(ApplyOutcome.SENT, verdict.outcome)
    }

    @Test
    fun decide_noReadback_rejected_isSent() {
        val verdict = ApplyPolicy.decide(Region.FCC, writesOk = true, acked = 0, rejected = 3, readback = null)
        assertEquals(ApplyOutcome.SENT, verdict.outcome)
    }

    @Test
    fun decide_noReadback_ackedAndRejected_isSent() {
        val verdict = ApplyPolicy.decide(Region.CE, writesOk = true, acked = 2, rejected = 1, readback = null)
        assertEquals(ApplyOutcome.SENT, verdict.outcome)
    }

    @Test
    fun decide_noReadback_neitherAckedNorRejected_isSent() {
        val verdict = ApplyPolicy.decide(Region.FCC, writesOk = true, acked = 0, rejected = 0, readback = null)
        assertEquals(ApplyOutcome.SENT, verdict.outcome)
    }

    @Test
    fun decide_unsupportedReadback_isSentNotVerified() {
        // A non-European letter run is not automatically FCC evidence.
        val verdict = ApplyPolicy.decide(
            Region.FCC,
            writesOk = true,
            acked = 5,
            rejected = 0,
            readback = "ZZ"
        )
        assertEquals(ApplyOutcome.SENT, verdict.outcome)
    }

    @Test
    fun isSupportedRegionCode_knownAndUnknownCodes() {
        assertTrue(ApplyPolicy.isSupportedRegionCode("AU"))
        assertTrue(ApplyPolicy.isSupportedRegionCode("DE"))
        assertTrue(ApplyPolicy.isSupportedRegionCode("JP"))
        assertFalse(ApplyPolicy.isSupportedRegionCode("ZZ"))
        assertFalse(ApplyPolicy.isSupportedRegionCode("A"))
    }

    // ---- isEurope ---------------------------------------------------------

    @Test
    fun isEurope_europeanCodes_areTrue() {
        for (code in listOf("DE", "CE", "FR", "IT", "ES", "GB")) {
            assertTrue("$code should be European", ApplyPolicy.isEurope(code))
        }
    }

    @Test
    fun isFccRegion_fccStyleCodes_areTrue() {
        for (code in listOf("AU", "NZ", "US", "USA", "CA")) {
            assertTrue("$code should be FCC-style", ApplyPolicy.isFccRegion(code))
        }
    }

    @Test
    fun isFccRegion_otherRegions_areFalse() {
        for (code in listOf("DE", "GB", "KR", "JP", "CN", "RU", "ZZ", "")) {
            assertFalse("$code must not be FCC-style", ApplyPolicy.isFccRegion(code))
        }
    }

    @Test
    fun isEurope_nonEuropeanCodes_areFalse() {
        for (code in listOf("AU", "US", "RU", "UA", "")) {
            assertFalse("'$code' should not be European", ApplyPolicy.isEurope(code))
        }
    }

    @Test
    fun isEurope_isCaseInsensitiveAndTrims() {
        assertTrue(ApplyPolicy.isEurope("de"))
        assertTrue(ApplyPolicy.isEurope("  FR "))
        assertFalse(ApplyPolicy.isEurope(" au "))
    }

    // ---- describeLinkMode -------------------------------------------------

    @Test
    fun describeLinkMode_eachModeHasDistinctLabel() {
        val labels = WlmProbe.LinkMode.entries.map { ApplyPolicy.describeLinkMode(it) }
        assertEquals(labels.size, labels.toSet().size)
    }

    @Test
    fun describeLinkMode_hybridMentionsActive() {
        val label = ApplyPolicy.describeLinkMode(WlmProbe.LinkMode.HYBRID)
        assertTrue("HYBRID label should mention active: $label", label.contains("active", ignoreCase = true))
    }

    @Test
    fun describeLinkMode_unknownSaysUnavailable() {
        val label = ApplyPolicy.describeLinkMode(WlmProbe.LinkMode.UNKNOWN)
        assertTrue("UNKNOWN label should say unavailable: $label", label.contains("unavailable", ignoreCase = true))
    }
}
