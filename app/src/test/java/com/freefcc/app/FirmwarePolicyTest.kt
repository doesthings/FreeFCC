package com.freefcc.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the pure November 2026 firmware-transition policy used to warn
 * honestly and to decide whether another local transport attempt is useful.
 */
class FirmwarePolicyTest {

    @Test
    fun parse_acceptsFourComponentVersion() {
        assertEquals(
            FirmwarePolicy.Version(1, 0, 900, 0),
            FirmwarePolicy.parse("01.00.0900")
        )
        assertEquals(
            FirmwarePolicy.Version(1, 0, 1000, 0),
            FirmwarePolicy.parse("v1.0.1000.0")
        )
    }

    @Test
    fun parse_rejectsMalformedVersions() {
        assertNull(FirmwarePolicy.parse(null))
        assertNull(FirmwarePolicy.parse("1.0.900.0.1"))
        assertNull(FirmwarePolicy.parse("1.x.900.0"))
        assertNull(FirmwarePolicy.parse("1.-1.900.0"))
    }

    @Test
    fun aircraftLabel_recognizesSupportedNames() {
        assertEquals("Mavic 4 Pro", FirmwarePolicy.aircraftLabel("DJI Mavic 4 Pro"))
        assertEquals("Air 3S", FirmwarePolicy.aircraftLabel("air3s"))
        assertEquals("Mini 5 Pro", FirmwarePolicy.aircraftLabel("mini5pro"))
        assertEquals("Mini 4 Pro", FirmwarePolicy.aircraftLabel("Mini 4 Pro"))
        assertEquals("Avata 360", FirmwarePolicy.aircraftLabel("AVATA360"))
        assertEquals("Neo 2", FirmwarePolicy.aircraftLabel("neo2"))
        assertEquals("Lito X1", FirmwarePolicy.aircraftLabel("Lito X1"))
        assertNull(FirmwarePolicy.aircraftLabel("unknown aircraft"))
    }

    @Test
    fun breakingVersion_detectsEachKnownThreshold() {
        assertTrue(FirmwarePolicy.isAtOrBeyondBreakingVersion("Mavic 4 Pro", "01.00.1000"))
        assertTrue(FirmwarePolicy.isAtOrBeyondBreakingVersion("Air 3S", "01.00.1900"))
        assertTrue(FirmwarePolicy.isAtOrBeyondBreakingVersion("Mini 5 Pro", "01.00.0900"))
        assertTrue(FirmwarePolicy.isAtOrBeyondBreakingVersion("Mini 4 Pro", "01.00.1200"))
        assertTrue(FirmwarePolicy.isAtOrBeyondBreakingVersion("Avata 360", "01.00.0900"))
        assertTrue(FirmwarePolicy.isAtOrBeyondBreakingVersion("Neo 2", "01.00.0900"))
        assertTrue(FirmwarePolicy.isAtOrBeyondBreakingVersion("Lito X1", "01.00.0600"))
    }

    @Test
    fun breakingVersion_priorReleasesAreNotFlagged() {
        assertFalse(FirmwarePolicy.isAtOrBeyondBreakingVersion("Mavic 4 Pro", "01.00.0900"))
        assertFalse(FirmwarePolicy.isAtOrBeyondBreakingVersion("Mini 5 Pro", "01.00.0800"))
        assertFalse(FirmwarePolicy.isAtOrBeyondBreakingVersion("Avata 360", "01.00.0800"))
        assertFalse(FirmwarePolicy.isAtOrBeyondBreakingVersion("Lito X1", "01.00.0400"))
    }

    @Test
    fun breakingVersion_unknownOrMalformedInputIsFalse() {
        assertFalse(FirmwarePolicy.isAtOrBeyondBreakingVersion(null, "01.00.1000"))
        assertFalse(FirmwarePolicy.isAtOrBeyondBreakingVersion("Mavic 4 Pro", null))
        assertFalse(FirmwarePolicy.isAtOrBeyondBreakingVersion("Mavic 4 Pro", "not-a-version"))
        assertFalse(FirmwarePolicy.isAtOrBeyondBreakingVersion("Unknown", "01.00.1000"))
    }

    @Test
    fun newerCommandExchange_matchesBreakingPolicy() {
        assertTrue(FirmwarePolicy.isNewerCommandExchange("Mini 5 Pro", "01.00.0900"))
        assertFalse(FirmwarePolicy.isNewerCommandExchange("Mini 5 Pro", "01.00.0700"))
    }

    @Test
    fun retryAlternateTransport_newerFirmwareEvenWithReadback() {
        assertTrue(
            FirmwarePolicy.shouldRetryAlternateTransport(
                aircraftText = "Mavic 4 Pro",
                firmwareText = "01.00.1000",
                firstWritesOk = true,
                firstReadback = "DE",
                firstAcked = 5
            )
        )
    }

    @Test
    fun retryAlternateTransport_olderFirmwareRequiresNoReadbackAndNoAcks() {
        assertFalse(
            FirmwarePolicy.shouldRetryAlternateTransport(
                aircraftText = "Mini 5 Pro",
                firmwareText = "01.00.0700",
                firstWritesOk = true,
                firstReadback = "AU",
                firstAcked = 0
            )
        )
        assertFalse(
            FirmwarePolicy.shouldRetryAlternateTransport(
                aircraftText = "Mini 5 Pro",
                firmwareText = "01.00.0700",
                firstWritesOk = true,
                firstReadback = null,
                firstAcked = 1
            )
        )
        assertTrue(
            FirmwarePolicy.shouldRetryAlternateTransport(
                aircraftText = "Mini 5 Pro",
                firmwareText = "01.00.0700",
                firstWritesOk = true,
                firstReadback = null,
                firstAcked = 0
            )
        )
    }

    @Test
    fun retryAlternateTransport_failedWriteNeverRetries() {
        assertFalse(
            FirmwarePolicy.shouldRetryAlternateTransport(
                aircraftText = "Mavic 4 Pro",
                firmwareText = "01.00.1000",
                firstWritesOk = false,
                firstReadback = null,
                firstAcked = 0
            )
        )
    }

    @Test
    fun newerFirmwareMessage_namesAircraftAndVersion() {
        val message = FirmwarePolicy.newerFirmwareMessage("Mavic 4 Pro", "01.00.1000")
        assertTrue(message.contains("Mavic 4 Pro"))
        assertTrue(message.contains("1.0.1000.0"))
        assertTrue(message.contains("newer command exchange"))
    }

    @Test
    fun newerFirmwareMessage_fallsBackToGenericWording() {
        val message = FirmwarePolicy.newerFirmwareMessage(null, null)
        assertTrue(message.contains("newer command exchange"))
        assertTrue(message.contains("FCC diagnostic"))
    }
}
