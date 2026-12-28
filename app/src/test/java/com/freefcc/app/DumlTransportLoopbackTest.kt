package com.freefcc.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.net.ServerSocket
import java.util.Collections
import kotlin.concurrent.thread

/**
 * End-to-end check of the FCC send path over a loopback DUML proxy.
 *
 * The v1.6.0 regression was not a broken frame builder — the full FCC set was
 * simply never sent (a five-frame "probe" profile won and the fallback never
 * ran). This test stands a fake proxy on a random port, calls the real
 * [DumlTransport.sendFrames] with rounds = 2, and asserts that every frame of
 * every round actually reached the socket, in order, byte for byte.
 */
class DumlTransportLoopbackTest {

    private fun frame(cmdSet: Int, cmdId: Int, dst: Int, payload: String): ByteArray =
        DumlBuilder().buildFrame(
            DumlFrame(
                sender = 130,
                cmdType = 32,
                cmdSet = cmdSet,
                cmdId = cmdId,
                dst = dst,
                payload = payload.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            )
        )

    private fun readFrame(input: DataInputStream): ByteArray {
        val header = ByteArray(3)
        input.readFully(header)
        val total = (header[1].toInt() and 0xFF) or ((header[2].toInt() and 0x03) shl 8)
        val rest = ByteArray(total - 3)
        input.readFully(rest)
        return header + rest
    }

    @Test
    fun sendFrames_deliversEveryFrameOfEveryRound() {
        // The exact 21-frame v1.5.5 FCC sequence, in profile order.
        val frames = listOf(
            frame(16, 88, 18, "030100"),
            frame(6, 114, 6, "00000000000100"),
            frame(3, 249, 3, "8a237103f401"),
            frame(0, 0, 31, "000001"),
            frame(0, 50, 111, "3131000000"),
            frame(3, 175, 3, "032400000000000000"),
            frame(7, 48, 9, "41550000415500000100"),
            frame(7, 48, 9, "41550000415500000100"),
            frame(9, 39, 9, "00024800ffff0200000000"),
            frame(9, 39, 9, "00026300ffff0300000000"),
            frame(7, 24, 7, "ff415500"),
            frame(7, 25, 9, "c0"),
            frame(3, 249, 146, "d04aeffb01"),
            frame(3, 249, 146, "d04aeffb00"),
            frame(0, 229, 111, "323201"),
            frame(3, 249, 3, "236b820101"),
            frame(3, 249, 3, "8773e68a01"),
            frame(6, 140, 9, "000300"),
            frame(6, 140, 9, "000100"),
            frame(6, 114, 6, "000000000001ff"),
            frame(16, 88, 18, "030100")
        )

        ServerSocket(0).use { server ->
            val received = Collections.synchronizedList(mutableListOf<ByteArray>())
            val acceptor = thread(isDaemon = true) {
                repeat(frames.size * 2) {
                    server.accept().use { socket ->
                        received.add(readFrame(DataInputStream(socket.getInputStream())))
                    }
                }
            }

            val sent = DumlTransport().sendFrames(
                frames = frames,
                rounds = 2,
                interFrameDelayMs = 0,
                interRoundDelayMs = 0,
                readWindowMs = 20,
                port = server.localPort
            )
            acceptor.join(5_000)

            assertTrue("every write must succeed", sent)
            assertEquals("both rounds must reach the proxy", frames.size * 2, received.size)
            fun hex(bs: List<ByteArray>) = bs.map { b -> b.joinToString("") { "%02x".format(it) } }
            assertEquals(
                "frames must arrive in profile order",
                hex(frames + frames),
                hex(received.toList())
            )
        }
    }

    @Test
    fun routedApplyWritesLearnedComponentIndexWithValidCrc() {
        val telemetry = DumlBuilder().buildFrame(
            DumlFrame(sender = 0x49, cmdType = 0, cmdSet = 3, cmdId = 12, dst = 130, payload = byteArrayOf(1))
        )
        DumlTransport.learnedRoutes.clear()
        DumlTransport.learnedRoutes.record(telemetry)
        try {
            val base = frame(7, 0x19, 9, "c0")
            ServerSocket(0).use { server ->
                val received = Collections.synchronizedList(mutableListOf<ByteArray>())
                val acceptor = thread(isDaemon = true) {
                    server.accept().use { socket ->
                        received.add(readFrame(DataInputStream(socket.getInputStream())))
                    }
                }
                val report = DumlTransport().sendFramesDetailed(
                    frames = listOf(base),
                    rounds = 1,
                    interFrameDelayMs = 0,
                    interRoundDelayMs = 0,
                    readWindowMs = 20,
                    port = server.localPort,
                    datagram = false,
                    routeFrames = true
                )
                acceptor.join(5_000)
                assertTrue(report.allWritesOk)
                assertEquals(1, received.size)
                val written = received[0]
                assertEquals("dst must carry the learned index 2", 0x49, written[5].toInt() and 0xFF)
                assertEquals(written.size, DumlBuilder.validFrameLength(written, 0))
                assertEquals(0x49, report.acks.single().dst)
            }
        } finally {
            DumlTransport.learnedRoutes.clear()
        }
    }

    @Test
    fun passiveListenerLearnsSenderRouteFromProxyTelemetry() {
        val telemetry = DumlBuilder().buildFrame(
            DumlFrame(sender = 0x49, cmdType = 0, cmdSet = 3, cmdId = 12, dst = 130, payload = byteArrayOf(1))
        )
        DumlTransport.learnedRoutes.clear()
        try {
            ServerSocket(0).use { server ->
                val acceptor = thread(isDaemon = true) {
                    server.accept().use { socket ->
                        repeat(10) {
                            socket.getOutputStream().write(telemetry)
                            socket.getOutputStream().flush()
                            Thread.sleep(30)
                        }
                        Thread.sleep(300)
                    }
                }
                val transport = DumlTransport()
                assertTrue(transport.listenTcpPassive(400, server.localPort))
                acceptor.join(5_000)
                assertTrue(DumlTransport.learnedRoutes.hasLearnedRoutes())
                assertEquals("learned index applies to future routed frames", 0x49, DumlTransport.learnedRoutes.destination(9))
            }
        } finally {
            DumlTransport.learnedRoutes.clear()
        }
    }
}
