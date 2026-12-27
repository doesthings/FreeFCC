package com.freefcc.app

/** Immutable for one apply or diagnostic. Never reuse routes across aircraft. */
class FccRouting private constructor(
    private val indices: IntArray?,
    val datagram: Boolean,
    val compact: Boolean = false
) {
    val routed get() = indices != null
    val frameDelay get() = if (datagram) 50L else 150L
    val roundDelay get() = if (datagram) 150L else 400L

    fun destination(address: Int): Int {
        if (indices == null || address !in 0..31) return address
        val index = indices[address]
        return if (index > 0) address or (index shl 5) else address
    }

    fun describe(): String {
        val link = if (datagram) "WLM" else "TCP"
        if (compact) return "Compact $link (5 frames)"
        if (indices == null) return "Legacy TCP (no applicable route table)"
        return "Routed $link: " + indices.indices.filter { indices[it] > 0 }
            .joinToString { "%02x→%02x".format(it, destination(it)) }
    }

    companion object {
        val legacy = FccRouting(null, false)

        private fun tcpOnly(model: String) = model.equals("rm510", true) || model.equals("rm700", true)

        fun compact(model: String, wlmAvailable: Boolean) =
            FccRouting(null, wlmAvailable && !tcpOnly(model), compact = true)

        internal fun hasRoutes(data: ByteArray) = decode(data) != null

        internal fun parse(data: ByteArray, model: String, viaWlm: Boolean): FccRouting {
            val indices = decode(data) ?: return legacy
            return FccRouting(indices, viaWlm && !tcpOnly(model))
        }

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
                            val old = indices[type]
                            indices[type] = if (old == 0 || old == index) index else -1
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
