// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core.proto


/**
 * Meshtastic stream framing (serial and TCP): 0x94 0xC3, 16-bit big-endian length, protobuf payload.
 * Ported from efmesh-setup src/framing.js.
 */
object Framing {
    const val START1 = 0x94
    const val START2 = 0xC3
    const val MAX_PAYLOAD = 512

    fun encode(payload: ByteArray): ByteArray {
        require(payload.size <= MAX_PAYLOAD) { "payload ${payload.size} > $MAX_PAYLOAD" }
        val out = ByteArray(4 + payload.size)
        out[0] = START1.toByte(); out[1] = START2.toByte()
        out[2] = (payload.size shr 8).toByte(); out[3] = (payload.size and 0xFF).toByte()
        payload.copyInto(out, 4)
        return out
    }
}

/** Incremental decoder. [push] returns complete payloads; bytes outside frames (debug log text) go to [onText]. */
class FrameDecoder(private val onText: ((String) -> Unit)? = null) {
    private var buf = ByteArray(0)

    fun push(chunk: ByteArray): List<ByteArray> {
        buf += chunk
        val frames = mutableListOf<ByteArray>()
        while (true) {
            var i = -1
            for (k in 0 until buf.size - 1) {
                if ((buf[k].toInt() and 0xFF) == Framing.START1 && (buf[k + 1].toInt() and 0xFF) == Framing.START2) { i = k; break }
            }
            if (i < 0) {
                // keep a trailing START1 that may begin a header in the next chunk
                val keep = if (buf.isNotEmpty() && (buf.last().toInt() and 0xFF) == Framing.START1) 1 else 0
                text(buf.copyOfRange(0, buf.size - keep))
                buf = buf.copyOfRange(buf.size - keep, buf.size)
                return frames
            }
            if (i > 0) { text(buf.copyOfRange(0, i)); buf = buf.copyOfRange(i, buf.size) }
            if (buf.size < 4) return frames
            val len = ((buf[2].toInt() and 0xFF) shl 8) or (buf[3].toInt() and 0xFF)
            if (len > Framing.MAX_PAYLOAD) { buf = buf.copyOfRange(1, buf.size); continue } // false header: resync
            if (buf.size < 4 + len) return frames
            frames += buf.copyOfRange(4, 4 + len)
            buf = buf.copyOfRange(4 + len, buf.size)
        }
    }

    private fun text(bytes: ByteArray) {
        if (bytes.isNotEmpty()) onText?.invoke(bytes.toString(Charsets.UTF_8))
    }

    /** For tests: bytes held back waiting for the rest of a frame. */
    internal fun pending(): Int = buf.size

}
