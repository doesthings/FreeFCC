package com.freefcc.app

enum class FccMode(val label: String) { AUTO("Auto"), NEW_FW("New FW"), COMPACT("Compact") }

/** Immutable for one apply or diagnostic. Never reuse routes across aircraft. */
class FccRouting private constructor(
    private val indices: IntArray?,
    val datagram: Boolean,
    val compact: Boolean = false,
    private val source: Source = Source.NONE,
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
        return "$label · " + source.name.lowercase() + ": " + indices.indices.filter { indices[it] > 0 }
            .joinToString { "%02x→%02x".format(it, destination(it)) }
    }

    fun forMode(mode: FccMode, model: String, wlmAvailable: Boolean): FccRouting {
        if (mode == FccMode.AUTO) return this
        return FccRouting(indices, wlmAvailable && !tcpOnly(model), mode == FccMode.COMPACT,
            source, newFirmware = mode == FccMode.NEW_FW)
    }

    /**
     * Learned component route table, mirroring how the controller link
     * addresses components. A sender byte carries the route index in bits 7..5
     * and the component type in bits 4..0. A single valid frame is enough to
     * learn a route; later observations overwrite earlier ones. The same
     * 0xB8 route table payload is also merged when a component advertises it.
     *
     * The transport keeps one instance for the connection lifetime and clears
     * it when the controller link is opened again.
     */
    internal class Observations {
        private val routes = IntArray(32)
        private var tableSeen = false

        @Synchronized
        fun record(data: ByteArray) {
            var pos = 0
            while (pos + 13 <= data.size) {
                val length = DumlBuilder.validFrameLength(data, pos)
                if (length == 0) {
                    pos++
                    continue
                }
                val sender = data[pos + 4].toInt() and 255
                learn(sender and 31, sender ushr 5)
                pos += length
            }
        }

        /** Merges another observation's learned routes into this one (last wins). */
        @Synchronized
        internal fun mergeFrom(other: Observations) {
            val copy = other.snapshotRoutes()
            for (type in routes.indices) if (copy[type] > 0) routes[type] = copy[type]
            if (other.hasTable()) tableSeen = true
        }

        @Synchronized
        private fun snapshotRoutes(): IntArray = routes.copyOf()

        @Synchronized
        private fun hasTable(): Boolean = tableSeen

        /** Merges a 0xB8 route table payload into this table. */
        @Synchronized
        internal fun learnTable(payload: ByteArray) {
            val table = decode(payload) ?: return
            for (type in table.indices) if (table[type] > 0) routes[type] = table[type]
            tableSeen = true
        }

        fun result(model: String, viaWlm: Boolean, reply: ByteArray? = null): FccRouting {
            val direct = reply?.let { decode(it) }
            synchronized(this) {
                if (direct != null) {
                    for (type in direct.indices) if (direct[type] > 0) routes[type] = direct[type]
                    tableSeen = true
                }
                if (routes.none { it > 0 }) return legacy
                val source = when {
                    direct != null -> Source.REPLY
                    tableSeen -> Source.BROADCAST
                    else -> Source.OBSERVED
                }
                return FccRouting(routes.copyOf(), viaWlm && !tcpOnly(model), source = source)
            }
        }

        /** Live destination for a frame about to be written (no index bits set). */
        @Synchronized
        fun destination(address: Int): Int {
            if (address !in 0..31) return address
            val index = routes[address]
            return if (index > 0) address or (index shl 5) else address
        }

        @Synchronized
        fun hasLearnedRoutes(): Boolean = routes.any { it > 0 }

        @Synchronized
        fun clear() {
            routes.fill(0)
            tableSeen = false
        }

        @Synchronized
        internal fun learn(type: Int, index: Int): Boolean {
            if (type !in 0..31 || index !in 1..7) return false
            routes[type] = index
            return true
        }
    }

    companion object {
        val legacy = FccRouting(null, false)

        private fun tcpOnly(model: String) = model.equals("rm510", true) || model.equals("rm700", true)

        internal fun hasRoutes(data: ByteArray) = decode(data)?.any { it > 0 } == true

        /** General 0xB8: 8-byte header, length-delimited groups, then variable host records. */
        private fun decode(data: ByteArray): IntArray? {
            fun u8(i: Int) = data[i].toInt() and 255
            fun u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
            if (data.size < 8 || u8(0) != 0 || u8(3) != 1) return null
            val end = 8 + u16(6)
            if (end > data.size) return null
            val indices = IntArray(32)
            var any = false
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
                            indices[type] = index
                            any = true
                        }
                    }
                }
                pos = groupEnd
            }
            return indices.takeIf { any }
        }
    }
}
