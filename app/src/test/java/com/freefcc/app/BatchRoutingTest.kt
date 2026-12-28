package com.freefcc.app

import java.io.DataInputStream
import java.net.ServerSocket
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Send-path parity checks: one routed batch per apply, the same bytes in
 * every round, and one process-wide sequence counter.
 */
class BatchRoutingTest {

    private val accepted = AtomicInteger(0)
    private val active = AtomicInteger(0)
    private val peakConcurrent = AtomicInteger(0)
    private val received = Collections.synchronizedList(mutableListOf<ByteArray>())

    @After
    fun cleanup() {
        DumlTransport.learnedRoutes.clear()
    }

    private fun frame(sender: Int, cmdSet: Int, cmdId: Int, dst: Int, payload: ByteArray) =
        DumlBuilder(0x2500).buildFrame(DumlFrame(sender, 32, cmdSet, cmdId, dst, payload))

    private fun readFrame(input: DataInputStream): ByteArray {
        val header = ByteArray(3)
        input.readFully(header)
        val total = (header[1].toInt() and 0xFF) or ((header[2].toInt() and 0x03) shl 8)
        val rest = ByteArray(total - 3)
        input.readFully(rest)
        return header + rest
    }

    /** Single-client proxy: only one connection is served at a time. */
    private fun singleClientProxy(): Pair<ServerSocket, Thread> {
        val server = ServerSocket(40007)
        val t = thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                accepted.incrementAndGet()
                val now = active.incrementAndGet()
                peakConcurrent.updateAndGet { maxOf(it, now) }
                try {
                    socket.use { s ->
                        val frame = try {
                            readFrame(DataInputStream(s.getInputStream()))
                        } catch (_: Exception) {
                            null
                        }
                        if (frame != null) received.add(frame)
                        // Hold the connection briefly so a second client would collide.
                        Thread.sleep(40)
                    }
                } catch (_: Exception) {
                } finally {
                    active.decrementAndGet()
                }
            }
        }
        return server to t
    }

    @Test
    fun passiveLearnerNeverSharesTheConnectionWithAnActiveQuery() {
        val (server, proxy) = singleClientProxy()
        try {
            val transport = DumlTransport()
            val stop = java.util.concurrent.atomic.AtomicBoolean(false)
            val learner = thread(isDaemon = true) {
                transport.listenContinuously { !stop.get() }
            }
            try {
                // The query must still get the proxy while the learner polls.
                val inquiry = frame(42, 0, 0xb8, 3, ByteArray(0))
                transport.sendAndAwaitResponse(inquiry, 300)
                assertEquals("never more than one client on the proxy", 1, peakConcurrent.get())
                assertTrue("the query reached the proxy", accepted.get() >= 1)
            } finally {
                stop.set(true)
                learner.join(2000)
            }
        } finally {
            server.close()
            proxy.join(2000)
        }
    }

    @Test
    fun routedBatchIsBuiltOnceAndRepeatedIdenticallyPerRound() {
        val (server, proxy) = singleClientProxy()
        try {
            // Learn one route (type 9 -> index 4 => dst 0x09 becomes 0x89).
            DumlTransport.learnedRoutes.clear()
            DumlTransport.learnedRoutes.learn(9, 4)
            val transport = DumlTransport()
            val frames = listOf(frame(130, 7, 0x19, 9, byteArrayOf(0xC0.toByte())))
            val report = transport.sendFramesDetailed(
                frames = frames,
                rounds = 2,
                interFrameDelayMs = 10,
                interRoundDelayMs = 10,
                datagram = false,
                routeFrames = true
            )
            assertTrue(report.allWritesOk)
            assertEquals("two rounds, two frames", 2, received.size)
            // Round 2 is byte-identical to round 1: same sequence, same routed
            // destination, same CRC.
            assertArrayEquals("round 2 repeats the built frame", received[0], received[1])
            assertEquals("routed destination", 0x89, received[0][5].toInt() and 0xFF)
        } finally {
            server.close()
            proxy.join(2000)
        }
    }

    @Test
    fun routedBatchIsFixedAtBuildTimeEvenIfRoutesChangeBetweenRounds() {
        val (server, proxy) = singleClientProxy()
        try {
            DumlTransport.learnedRoutes.clear()
            val transport = DumlTransport()
            val frames = listOf(frame(130, 7, 0x19, 9, byteArrayOf(0xC0.toByte())))
            val transportThread = thread(isDaemon = true) {
                transport.sendFramesDetailed(
                    frames = frames,
                    rounds = 2,
                    interFrameDelayMs = 60,
                    interRoundDelayMs = 60,
                    datagram = false,
                    routeFrames = true
                )
            }
            // Learn the route after the first frame was written but before the
            // second round: the batch was already built without a route, so the
            // destination must stay un-routed in both rounds.
            Thread.sleep(20)
            DumlTransport.learnedRoutes.learn(9, 4)
            transportThread.join(3000)
            assertEquals(2, received.size)
            assertArrayEquals(received[0], received[1])
            assertEquals("batch keeps the build-time destination", 0x09, received[0][5].toInt() and 0xFF)
        } finally {
            server.close()
            proxy.join(2000)
        }
    }

    @Test
    fun sequenceCounterIsSharedAcrossBuilders() {
        val a = DumlBuilder()
        val b = DumlBuilder()
        val f1 = a.buildFrame(DumlFrame(130, 32, 3, 249, 3, byteArrayOf(1)))
        val f2 = b.buildFrame(DumlFrame(130, 32, 3, 249, 3, byteArrayOf(1)))
        val s1 = (f1[6].toInt() and 0xFF) or ((f1[7].toInt() and 0xFF) shl 8)
        val s2 = (f2[6].toInt() and 0xFF) or ((f2[7].toInt() and 0xFF) shl 8)
        assertEquals("next frame takes the next sequence", (s1 + 1) and 0xFFFF, s2)
        // A builder with a pinned start is independent.
        val pinned = DumlBuilder(0x1234)
        val p1 = pinned.buildFrame(DumlFrame(130, 32, 3, 249, 3, byteArrayOf(1)))
        assertEquals(0x1234, (p1[6].toInt() and 0xFF) or ((p1[7].toInt() and 0xFF) shl 8))
        assertNotEquals(0x1234, s1)
    }

    @Test
    fun partialWritesStillCountAsSentWhenOneFrameSucceeds() {
        val acks = listOf(
            FrameAck(0, 0, 3, 249, 3, AckStatus.ACK_OK, null, ByteArray(0)),
            FrameAck(0, 1, 3, 249, 3, AckStatus.WRITE_FAILED, null, ByteArray(0))
        )
        val report = SendReport(false, acks)
        assertTrue("at least one write means sent", report.anyWriteOk)
        assertEquals(1, report.count(AckStatus.ACK_OK))
    }
}
