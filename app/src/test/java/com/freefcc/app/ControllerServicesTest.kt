package com.freefcc.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerServicesTest {
    private val props = mutableMapOf("init.svc.abc" to "running")
    private val writes = mutableListOf<String>()
    private val sleeps = mutableListOf<Long>()
    private var pollsUntilStopped = 2

    private fun services(device: String) = ControllerServices(
        device = device,
        setProp = { key, value ->
            writes += "$key=$value"
            props[key] = value
        },
        getProp = { key ->
            val value = props[key]
            if (key == "init.svc.abc" && pollsUntilStopped > 0) {
                pollsUntilStopped--
                if (pollsUntilStopped == 0) props["init.svc.abc"] = "stopped"
            }
            value
        },
        sleep = { sleeps += it }
    )

    @Test fun stopsServicesWaitsForAbcAndRestores() {
        val s = services("rc520")
        s.begin()
        assertEquals(listOf("sys.dji.switch_abc=0", "dji.blackbox_service=0"), writes)
        assertEquals(listOf(60L, 60L), sleeps)
        assertEquals("stopped", props["init.svc.abc"])
        s.end()
        assertEquals("1", props["sys.dji.switch_abc"])
        assertEquals("1", props["dji.blackbox_service"])
        assertEquals(0, s.activeDepth)
    }

    @Test fun referenceCountedBeginActsOnceAndRestoresAtZero() {
        val s = services("rc331")
        s.begin()
        s.begin()
        assertEquals(2, writes.size)
        assertEquals(2, s.activeDepth)
        s.end()
        assertEquals(2, writes.size)
        assertEquals(1, s.activeDepth)
        s.end()
        assertEquals(4, writes.size)
        assertEquals("1", props["sys.dji.switch_abc"])
        assertEquals(0, s.activeDepth)
    }

    @Test fun rm510IsSkipped() {
        val s = services("rm510")
        s.begin()
        assertTrue(writes.isEmpty())
        assertTrue(sleeps.isEmpty())
        assertEquals(0, s.activeDepth)
        s.end()
        assertTrue(writes.isEmpty())
    }

    @Test fun waitIsBoundedWhenAbcNeverStops() {
        pollsUntilStopped = Int.MAX_VALUE
        val s = services("rc331")
        s.begin()
        try {
            assertEquals(10, sleeps.size)
            assertTrue(sleeps.all { it == 60L })
            assertEquals("0", props["sys.dji.switch_abc"])
        } finally {
            // The guard is process-wide; always release it.
            s.end()
        }
        assertEquals(0, s.activeDepth)
    }

    @Test fun sharedGuardIsHeldAcrossTwoInstances() {
        val first = services("rc331")
        val second = services("rc331")
        first.begin()
        second.begin()
        assertEquals(2, first.activeDepth)
        // The second instance did not re-run the property writes.
        assertEquals(listOf("sys.dji.switch_abc=0", "dji.blackbox_service=0"), writes)
        second.end()
        assertEquals(1, first.activeDepth)
        assertEquals("0", props["sys.dji.switch_abc"])
        first.end()
        assertEquals(0, first.activeDepth)
        assertEquals("1", props["sys.dji.switch_abc"])
        assertEquals("1", props["dji.blackbox_service"])
    }

    @Test fun endWithoutBeginDoesNothing() {
        val s = services("rc331")
        s.end()
        assertTrue(writes.isEmpty())
        assertEquals(0, s.activeDepth)
    }
}
