package com.freefcc.app

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CellularSessionTest {
    private val serial = "1581ABCD12345678WXYZ"
    private val frames = mutableListOf<ByteArray>()
    private val ceFrames = mutableListOf<ByteArray>()
    private val pauses = mutableListOf<Long>()
    private var mode = WlmProbe.LinkMode.SDR
    private var setting = "0"
    private var allowed = true
    private var denyValue: String? = null
    private var failAt = 0
    private var switchMode = true
    private val link = object : CellularLink {
        override fun readMode() = mode
        override fun readSetting() = setting
        override fun setSetting(value: String): Boolean {
            if (allowed && value != denyValue) setting = value
            return allowed && value != denyValue
        }
        override fun write(frame: ByteArray): Boolean {
            frames += frame
            if (frames.size == failAt) return false
            if (frame[9].toInt() == 81 && switchMode) {
                mode = if (frame[13].toInt() == 1) WlmProbe.LinkMode.HYBRID else WlmProbe.LinkMode.SDR
            }
            return true
        }
        override fun writeCeFrame(frame: ByteArray): Boolean {
            ceFrames += frame
            return true
        }
    }
    private var held = false
    private val session = CellularSession(link, { held = it }, { pauses += it })

    @Test fun activationAndStopUseOnlyTargetedRequestsAndActualSerial() = runBlocking {
        assertTrue(session.change(serial, true).verified)
        assertTrue(held)
        assertEquals(13, frames.size)
        for (frame in frames) assertEquals(frame.size, DumlBuilder.validFrameLength(frame, 0))
        val setup = frames.take(10).map { it[10].toInt() }
        assertEquals(List(2) { listOf(88, 0, 48, 48, 88) }.flatten(), setup)
        assertArrayEquals(byteArrayOf(67,78,0,0,67,78,0,0,1,0), frames[2].copyOfRange(11,21))
        assertEquals(10, pauses.count { it == 30L })
        assertEquals(1, pauses.count { it == 200L })
        assertTrue(session.change(serial, false).verified)
        assertFalse(held)
        assertEquals("0", setting)
        assertEquals(14, frames.size)
        frames.drop(10).forEachIndexed { index, frame ->
            assertArrayEquals(byteArrayOf(2, -18), frame.copyOfRange(4, 6))
            assertArrayEquals(byteArrayOf(0,81,26,0,0,if (index == 3) 0 else 1), frame.copyOfRange(8,14))
            assertEquals(serial, String(frame, 14, frame.size - 16, Charsets.US_ASCII))
        }
    }

    @Test fun activationRepeatsOneRequestWithLinkTimingAndLeavesControlSet() = runBlocking {
        assertTrue(session.change(serial, true).verified)
        val requests = frames.drop(10)
        assertEquals(3, requests.size)
        assertTrue(requests.all { it.contentEquals(requests[0]) })
        assertEquals(3, pauses.count { it == 10L })
        assertEquals(4, pauses.count { it == 2000L })
        assertEquals("1", setting)
    }

    @Test fun invalidSerialNeverWrites() = runBlocking {
        for (s in listOf("WA341", "", serial.dropLast(1), serial + "A", "Ö" + serial.drop(1))) {
            assertFalse(session.change(s, true).verified)
        }
        assertTrue(frames.isEmpty())
        assertFalse(held)
    }

    @Test fun failedSetupWriteDoesNotBlockTheActivationRequest() = runBlocking {
        failAt = 3
        assertTrue(session.change(serial, true).verified)
        assertEquals(13, frames.size)
        assertTrue(held)
        assertEquals("1", setting)
    }

    @Test fun activationContinuesWhenLinkControlCannotBeSet() = runBlocking {
        allowed = false
        assertTrue(session.change(serial, true).verified)
        assertEquals(13, frames.size)
        assertTrue(held)
        assertEquals("0", setting)
    }

    @Test fun noLinkReadbackStillCountsTheActivationAsSent() = runBlocking {
        switchMode = false
        val result = session.change(serial, true)
        assertTrue(result.verified)
        assertEquals(WlmProbe.LinkMode.SDR, result.mode)
        assertTrue(result.message.contains("not confirmed"))
        assertEquals(13, frames.size)
        assertTrue(held)
    }

    @Test fun stopSendsRequestEvenWhenAlreadySdr() = runBlocking {
        held = true
        setting = ""
        assertTrue(session.change(serial, false).verified)
        assertFalse(held)
        assertEquals(1, frames.size)
        assertEquals("0", setting)
    }

    @Test fun failedStopWithUnconfirmedLinkStateStillClearsLinkControlAndKeepsFccPaused() = runBlocking {
        held = true
        setting = "1"
        mode = WlmProbe.LinkMode.HYBRID
        switchMode = false
        val result = session.change(serial, false)
        assertTrue(result.verified)
        assertTrue(result.message.contains("not confirmed"))
        assertTrue(held)
        assertEquals(1, frames.size)
        assertEquals("0", setting)
    }

    @Test fun stopWriteFailureClearsLinkControlAndReportsFailure() = runBlocking {
        held = true
        setting = "1"
        mode = WlmProbe.LinkMode.HYBRID
        failAt = 1
        val result = session.change(serial, false)
        assertFalse(result.verified)
        assertTrue(held)
        assertEquals(1, frames.size)
        assertEquals("0", setting)
    }

    @Test fun stopCleanupFailureStillReportsSdrAndReleasesHold() = runBlocking {
        held = true
        setting = "1"
        mode = WlmProbe.LinkMode.HYBRID
        denyValue = "0"
        val result = session.change(serial, false)
        assertTrue(result.verified)
        assertEquals(WlmProbe.LinkMode.SDR, result.mode)
        assertFalse(held)
        assertEquals("1", setting)
        assertTrue(result.message.contains("link control", ignoreCase = true))
    }

    @Test fun hybridReadingDoesNotBlockActivation() = runBlocking {
        mode = WlmProbe.LinkMode.HYBRID
        assertTrue(session.change(serial, true).verified)
        assertEquals(13, frames.size)
    }

    @Test fun restoreCeSendsFiveFrameBlockTwice() = runBlocking {
        assertTrue(session.restoreCe())
        assertEquals("CE block uses the stream transport path", 0, frames.size)
        assertEquals(10, ceFrames.size)
        val ce = byteArrayOf(68,69,0,0,68,69,0,0,1,0)
        repeat(2) { round ->
            val block = ceFrames.drop(round * 5).take(5)
            val shape = block.map { Triple(it[9].toInt(), it[10].toInt(), it[5].toInt()) }
            assertEquals(
                listOf(Triple(16, 88, 18), Triple(0, 0, 31), Triple(7, 48, 9), Triple(7, 48, 9), Triple(16, 88, 18)),
                shape
            )
            assertArrayEquals(ce, block[2].copyOfRange(11, 21))
            assertArrayEquals(ce, block[3].copyOfRange(11, 21))
        }
        assertEquals(10, pauses.count { it == 30L })
        assertEquals(1, pauses.count { it == 200L })
    }
}
