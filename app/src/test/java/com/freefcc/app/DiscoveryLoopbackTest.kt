package com.freefcc.app

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.ServerSocket
import java.util.Collections
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-end route-discovery checks against a fake DUML proxy on the local
 * loopback port the transport scans. Exercises the production discovery path
 * (route inquiry frames, table parsing, learning, link preference).
 */
class DiscoveryLoopbackTest {

    private val requestedDsts = Collections.synchronizedList(mutableListOf<Int>())
    private val proxyErrors = Collections.synchronizedList(mutableListOf<String>())

    @After
    fun clearRoutes() {
        DumlTransport.learnedRoutes.clear()
        requestedDsts.clear()
        proxyErrors.clear()
    }

    private fun readFrame(input: DataInputStream): ByteArray {
        val header = ByteArray(3)
        input.readFully(header)
        val total = (header[1].toInt() and 0xFF) or ((header[2].toInt() and 0x03) shl 8)
        val rest = ByteArray(total - 3)
        input.readFully(rest)
        return header + rest
    }

    private fun responseTo(request: ByteArray, sender: Int, payload: ByteArray): ByteArray {
        val b = DumlBuilder(0x3000).buildFrame(
            DumlFrame(sender, 128, 0, 0xb8, request[4].toInt() and 0xFF, payload)
        )
        // Echo the request sequence so the reply matches strictly.
        b[6] = request[6]
        b[7] = request[7]
        val crc = DumlBuilder.crc16(b, 0, b.size - 2)
        b[b.size - 2] = (crc and 0xFF).toByte()
        b[b.size - 1] = ((crc shr 8) and 0xFF).toByte()
        return b
    }

    private fun proxy(server: ServerSocket, table: ByteArray?, telemetry: ByteArray?) = thread(isDaemon = true) {
        try {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                try {
                    socket.use { s ->
                        val input = DataInputStream(s.getInputStream())
                        val out = DataOutputStream(s.getOutputStream())
                        val request = readFrame(input)
                        val dst = request[5].toInt() and 0xFF
                        requestedDsts.add(dst)
                        if (table != null && (request[9].toInt() == 0) && ((request[10].toInt() and 0xFF) == 0xb8)) {
                            out.write(responseTo(request, 0x86, table))
                            out.flush()
                        } else if (telemetry != null) {
                            out.write(telemetry)
                            out.flush()
                        }
                        // Close the connection: the reader finishes at EOF.
                    }
                } catch (_: java.io.EOFException) {
                    // Reachability probe with no data written.
                }
            }
        } catch (e: Exception) {
            proxyErrors.add(e.toString())
        }
    }

    private fun withProxy(table: ByteArray?, telemetry: ByteArray?, block: (ServerSocket) -> Unit) {
        val server = ServerSocket(40007)
        val t = proxy(server, table, telemetry)
        try {
            block(server)
        } finally {
            server.close()
            t.join(2000)
        }
    }

    @Test
    fun tcpRouteTableReplyIsLearnedAndUsed() {
        val table = byteArrayOf(
            0,0,0,1,0,0, 35,0,
            1,14,0, 1,0, 0,0,0,0,0,1,66, 2, 2,9, 4,3,
            2,15,0, 1,0, 0,0,0,0,0,0, 3, 1,6, 7,18, 0,7
        )
        withProxy(table = table, telemetry = null) { _ ->
            val logs = mutableListOf<String>()
            val routing = DumlTransport().discoverFccRouting("rc331", { logs.add(it) }, wirelessOnly = false)
            assertEquals("proxy errors", emptyList<String>(), proxyErrors.toList())
            assertTrue("routing learned: $logs", routing.routed)
            assertTrue("via TCP", !routing.datagram)
            assertEquals(0x49, routing.destination(9))
            assertEquals(0x83, routing.destination(3))
            assertEquals(0x26, routing.destination(6))
            assertEquals(0xf2, routing.destination(18))
            // Discovery stops at the first table reply queried in the reference order [3, 6, 0].
            assertEquals(listOf(3), requestedDsts.toList())
            assertTrue(logs.any { it.contains("Route table received over TCP") })
        }
    }

    @Test
    fun telemetryFromProxyTeachesObservedRouteWithoutTableReply() {
        val telemetry = DumlBuilder(0x3100).buildFrame(
            DumlFrame(sender = 0x49, cmdType = 0, cmdSet = 3, cmdId = 12, dst = 130, payload = byteArrayOf(1))
        )
        withProxy(table = null, telemetry = telemetry) { _ ->
            val routing = DumlTransport().discoverFccRouting("rc331", {}, wirelessOnly = false)
            assertEquals("proxy errors", emptyList<String>(), proxyErrors.toList())
            assertTrue("routing routed", routing.routed)
            assertEquals(0x49, routing.destination(9))
            // Queried the full reference TCP order when nothing answered the table query.
            assertEquals(listOf(3, 6, 0), requestedDsts.toList())
            assertFalse(routing.datagram)
        }
    }
}
