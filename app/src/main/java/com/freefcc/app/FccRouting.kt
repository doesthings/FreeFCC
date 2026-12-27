package com.freefcc.app

enum class FccMode(val label: String) { AUTO("Auto"), NEW_FW("New FW"), COMPACT("Compact") }

/** Immutable for one apply or diagnostic. Never reuse routes across aircraft. */
class FccRouting private constructor(
    private val indices: IntArray?,
    val datagram: Boolean,
    val compact: Boolean = false,
    private val source: Source = Source.NONE,
    private val supplemented: Boolean = false,
    private val newFirmware: Boolean = false
) {
    private enum class Source { NONE, OBSERVED, BROADCAST, REPLY }

    internal val wirelessOnly get() = datagram && indices != null
    internal fun preferStronger(other: FccRouting) = if (other.source > source) other else this

    val routed get() = indices != null || newFirmware
    val frameDelay get() = if (datagram) 50L else 150L
    val roundDelay get() = if (datagram) 150L else 400L

    fun destination(address: Int): Int {
        if (indices == null || address !in 0..31) return address
        val index = indices[address]
        return if (index > 0) address or (index shl 5) else address
    }

    fun describe(): String {
        val link = if (datagram) "WLM" else "TCP"
        val label = when {
            compact -> "Compact $link (5 frames)"
            newFirmware -> "New FW $link"
            else -> "Routed $link"
        }
        if (indices == null) return if (this === legacy) "Legacy TCP (no applicable routes)" else "$label · default addresses"
        val evidence = source.name.lowercase() + if (supplemented) " + observed" else ""
        return "$label · $evidence: " + indices.indices.filter { indices[it] > 0 }
            .joinToString { "%02x→%02x".format(it, destination(it)) }
    }

    fun forMode(mode: FccMode, model: String, wlmAvailable: Boolean): FccRouting {
        if (mode == FccMode.AUTO) return this
        return FccRouting(indices, wlmAvailable && !tcpOnly(model), mode == FccMode.COMPACT,
            source, supplemented, newFirmware = mode == FccMode.NEW_FW)
    }

    /** One discovery window, one link. A directed reply is never treated as a broadcast table. */
    internal class Observations {
        private val senders = IntArray(32)
        private val firstSequence = IntArray(32) { -1 }
        private val confirmed = BooleanArray(32)
        private var broadcast: IntArray? = null

        fun record(data: ByteArray) {
            var pos = 0
            while (pos + 13 <= data.size) {
                val length = DumlBuilder.validFrameLength(data, pos)
                if (length == 0) {
                    pos++
                    continue
                }
                val sender = data[pos + 4].toInt() and 255
                val type = sender and 31
                val index = sender ushr 5
                if (data[pos + 9].toInt() == 0 && data[pos + 10] == 0xb8.toByte()) {
                    if (data[pos + 5].toInt() == 31 && data[pos + 8].toInt() < 0 &&
                        (type == 0 || type == 3 || type == 6)) {
                        val table = decode(data.copyOfRange(pos + 11, pos + length - 2))
                        if (table != null) {
                            val old = broadcast
                            if (old == null) broadcast = table
                            else for (t in FCC_TARGETS) merge(old, t, table[t])
                        }
                    }
                } else if (index != 0 && type in FCC_TARGETS) {
                    val seq = (data[pos + 6].toInt() and 255) or ((data[pos + 7].toInt() and 255) shl 8)
                    merge(senders, type, index)
                    if (firstSequence[type] == -1) firstSequence[type] = seq
                    else if (firstSequence[type] != seq) confirmed[type] = true
                }
                pos += length
            }
        }

        fun result(model: String, viaWlm: Boolean, reply: ByteArray? = null): FccRouting {
            val direct = reply?.let { decode(it) }
            val advertised = broadcast
            val routes = direct ?: advertised?.clone() ?: IntArray(32)
            var observed = false
            for (type in FCC_TARGETS) {
                if (routes[type] == 0 && advertised != null) routes[type] = advertised[type]
                if (routes[type] == 0 && confirmed[type] && senders[type] > 0) {
                    routes[type] = senders[type]
                    observed = true
                }
            }
            if (FCC_TARGETS.none { routes[it] > 0 }) return legacy
            val source = when {
                direct != null -> Source.REPLY
                advertised != null -> Source.BROADCAST
                else -> Source.OBSERVED
            }
            return FccRouting(routes, viaWlm && !tcpOnly(model), source = source,
                supplemented = observed && source != Source.OBSERVED)
        }
    }

    companion object {
        val legacy = FccRouting(null, false)

        private fun tcpOnly(model: String) = model.equals("rm510", true) || model.equals("rm700", true)

        private fun merge(routes: IntArray, type: Int, index: Int) {
            if (index == 0) return
            val old = routes[type]
            routes[type] = if (old == 0 || old == index) index else -1
        }

        internal fun hasRoutes(data: ByteArray) = decode(data) != null

        /** General 0xB8: 8-byte header, length-delimited groups, then variable host records. */
        private fun decode(data: ByteArray): IntArray? {
            fun u8(i: Int) = data[i].toInt() and 255
            fun u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
            if (data.size < 8 || u8(0) != 0 || u8(3) != 1) return null
            val end = 8 + u16(6)
            if (end > data.size) return null
            val indices = IntArray(32)
            var pos = 8
            while (pos < end) {
                if (pos + 5 > end) return null
                val groupEnd = pos + 3 + u16(pos + 1)
                if (groupEnd > end || groupEnd < pos + 5) return null
                val records = u16(pos + 3)
                pos += 5
                repeat(records) {
                    if (pos + 7 > groupEnd) return null
                    pos += 6 + u8(pos + 5)
                    if (pos >= groupEnd) return null
                    val count = u8(pos++)
                    if (pos + count * 2 > groupEnd) return null
                    repeat(count) {
                        val index = u8(pos++)
                        val type = u8(pos++)
                        if (index in 1..7 && type in indices.indices) {
                            merge(indices, type, index)
                        }
                    }
                }
                pos = groupEnd
            }
            // Only a route used by the FCC profile can select the routed path.
            return indices.takeIf { FCC_TARGETS.any { type -> indices[type] > 0 } }
        }

        private val FCC_TARGETS = intArrayOf(3, 6, 7, 9, 18, 31)
    }
}
