// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core

import com.efmesh.core.proto.FrameDecoder
import com.efmesh.core.proto.Framing
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FramingTest {
    @Test fun roundTripAcrossChunks() {
        val p1 = ByteArray(300) { it.toByte() }; val p2 = byteArrayOf(1, 2, 3)
        val text = "INFO | boot ok\r\n".toByteArray()
        val stream = text + Framing.encode(p1) + text + Framing.encode(p2)
        val got = mutableListOf<ByteArray>(); val logs = StringBuilder()
        val d = FrameDecoder { logs.append(it) }
        var i = 0
        while (i < stream.size) { got += d.push(stream.copyOfRange(i, minOf(i + 7, stream.size))); i += 7 }
        assertEquals(2, got.size); assertArrayEquals(p1, got[0]); assertArrayEquals(p2, got[1]); assertTrue(logs.contains("boot ok"))
    }
    @Test fun falseHeaderResyncs() {
        val out = FrameDecoder().push(byteArrayOf(0x94.toByte(), 0xc3.toByte(), 0xff.toByte(), 0xff.toByte()) + Framing.encode(byteArrayOf(9)))
        assertEquals(1, out.size); assertArrayEquals(byteArrayOf(9), out[0])
    }
    @Test fun oversizeRefused() { assertThrows(IllegalArgumentException::class.java) { Framing.encode(ByteArray(513)) } }
}
