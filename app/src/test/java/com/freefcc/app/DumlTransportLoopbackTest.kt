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
        // A representative slice of the FCC profile: service mode, both RADIO
        // 06:72 region frames, and the AU + force-FCC writes.
        val frames = listOf(
            frame(16, 88, 18, "030100"),
            frame(6, 114, 6, "00000000000100"),
            frame(7, 48, 9, "41550000415500000100"),
            frame(9, 39, 9, "00024800ffff0200000000"),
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
}
