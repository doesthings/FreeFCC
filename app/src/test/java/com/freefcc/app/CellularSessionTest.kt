package com.freefcc.app

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CellularSessionTest {
    private val serial = "1581ABCD12345678WXYZ"
    private val frames = mutableListOf<ByteArray>()
    private val pauses = mutableListOf<Long>()
    private var mode = WlmProbe.LinkMode.SDR
    private var setting = "0"
    private var allowed = true
    private var failAt = 0
    private var switchMode = true
    private val link = object : CellularLink {
        override fun readMode() = mode
        override fun readSetting() = setting
        override fun setSetting(value: String): Boolean {
            if (allowed) setting = value
            return allowed
        }
        override fun write(frame: ByteArray): Boolean {
            frames += frame
            if (frames.size == failAt) return false
            if (frame[9].toInt() == 81 && switchMode) {
                mode = if (frame[13].toInt() == 1) WlmProbe.LinkMode.HYBRID else WlmProbe.LinkMode.SDR
            }
            return true
        }
    }
    private var held = false
    private val session = CellularSession(link, { held = it }, { pauses += it })

    @Test fun benchSendsOneRequestPerActionWithoutTouchingSettingsOrRegion() = runBlocking {
        val benchLink = object : CellularLink by link {
            override fun readSetting(): String = error("Bench must not access the controller setting")
            override fun setSetting(value: String): Boolean = error("Bench must not change the controller setting")
        }
        val bench = CellularSession(benchLink, { held = it }, { pauses += it })
        assertTrue(bench.change(serial, true, requestOnly = true).verified)
        assertTrue(held)
        assertEquals(1, frames.size)
        assertTrue(bench.change(serial, false, requestOnly = true).verified)
        assertFalse(held)
        assertEquals(2, frames.size)
        frames.forEachIndexed { index, frame ->
            assertEquals(frame.size, DumlBuilder.validFrameLength(frame, 0))
            assertArrayEquals(byteArrayOf(2, -18), frame.copyOfRange(4, 6))
            assertArrayEquals(byteArrayOf(0,81,26,0,0,if (index == 0) 1 else 0), frame.copyOfRange(8,14))
            assertEquals(serial, String(frame, 14, frame.size - 16, Charsets.US_ASCII))
        }
    }

    @Test fun benchRejectsInvalidPrerequisitesAndNeverRetriesUnconfirmedWrites() = runBlocking {
        assertFalse(session.change("WA341", true, requestOnly = true).verified)
        for (m in listOf(WlmProbe.LinkMode.UNKNOWN, WlmProbe.LinkMode.TRANSITIONAL)) {
            mode = m
            assertFalse(session.change(serial, true, requestOnly = true).verified)
        }
        mode = WlmProbe.LinkMode.HYBRID
        assertTrue(session.change(serial, true, requestOnly = true).verified)
        assertTrue(frames.isEmpty())
        assertFalse(held)
        mode = WlmProbe.LinkMode.SDR
        switchMode = false
        assertFalse(session.change(serial, true, requestOnly = true).verified)
        assertTrue(held)
        assertEquals(1, frames.size)
        mode = WlmProbe.LinkMode.HYBRID
        assertFalse(session.change(serial, false, requestOnly = true).verified)
        assertTrue(held)
        assertEquals(2, frames.size)
    }

    @Test fun benchInterruptedWriteCanStillBeStopped() = runBlocking {
        failAt = 1
        assertFalse(session.change(serial, true, requestOnly = true).verified)
        assertTrue(held)
        assertEquals(1, frames.size)
        assertTrue(session.change(serial, false, requestOnly = true).verified)
        assertFalse(held)
        assertEquals(0, frames.last()[13].toInt())
    }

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

    @Test fun invalidSerialAndUnavailableControllerNeverWrite() = runBlocking {
        for (s in listOf("WA341", "", serial.dropLast(1), serial + "A", "Ö" + serial.drop(1))) {
            assertFalse(session.change(s, true).verified)
        }
        for (m in listOf(WlmProbe.LinkMode.UNKNOWN, WlmProbe.LinkMode.TRANSITIONAL)) {
            mode = m
            assertFalse(session.change(serial, true).verified)
        }
        mode = WlmProbe.LinkMode.SDR
        setting = ""
        assertFalse(session.change(serial, true).verified)
        setting = "0"
        allowed = false
        assertFalse(session.change(serial, true).verified)
        assertTrue(frames.isEmpty())
        assertFalse(held)
    }

    @Test fun partialSetupStopsAndDoesNotPretendToRestoreTheRegion() = runBlocking {
        failAt = 3
        assertFalse(session.change(serial, true).verified)
        assertEquals(3, frames.size)
        assertTrue(held)
        assertEquals("0", setting)
    }

    @Test fun noHybridReadbackMeansUnverifiedEvenWhenAllWritesSucceed() = runBlocking {
        switchMode = false
        val result = session.change(serial, true)
        assertFalse(result.verified)
        assertEquals(WlmProbe.LinkMode.SDR, result.mode)
        assertEquals(13, frames.size)
        assertTrue(held)
    }

    @Test fun interruptedSessionCanBeClearedAfterRadioRestartWithoutAnotherCommand() = runBlocking {
        held = true
        setting = ""
        assertTrue(session.change(serial, false).verified)
        assertFalse(held)
        assertTrue(frames.isEmpty())
    }

    @Test fun failedStopKeepsFccPaused() = runBlocking {
        held = true
        setting = "1"
        mode = WlmProbe.LinkMode.HYBRID
        switchMode = false
        assertFalse(session.change(serial, false).verified)
        assertTrue(held)
        assertEquals(1, frames.size)
        assertEquals("1", setting)
    }

    @Test fun alreadyHybridDoesNotSendASecondActivation() = runBlocking {
        mode = WlmProbe.LinkMode.HYBRID
        assertTrue(session.change(serial, true).verified)
        assertTrue(frames.isEmpty())
    }
}
