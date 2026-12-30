// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core.radio

import com.efmesh.core.proto.FrameDecoder
import com.efmesh.core.proto.Framing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

class TransportClosedException(msg: String, cause: Throwable? = null) : IOException(msg, cause)

/** Link failures the app explains in their own words ("Why can't I talk?"). */
object LinkProblems {
    /** Start of a transport's reason when the phone's pairing with the radio is stale (the radio was reset or reflashed). */
    const val PAIRING = "pairing refused"
    fun isPairing(reason: String?): Boolean = reason?.startsWith(PAIRING) == true
}

/**
 * A link to one radio, at the level of whole protobufs: [send] takes one ToRadio, [receive] returns one
 * FromRadio. TCP/serial frame them (0x94C3); BLE carries one protobuf per characteristic read.
 */
interface RadioTransport {
    /** Human label for logs ("tcp 127.0.0.1:4403", "ble AB:CD"). Never contains secrets. */
    val label: String
    suspend fun open()
    suspend fun send(toRadio: ByteArray)
    /** Suspends for the next FromRadio. Throws [TransportClosedException] when the link is gone. */
    suspend fun receive(): ByteArray
    fun close()
}

/** Framed byte-stream transport (TCP to meshtasticd on port 4403, or any stream). */
abstract class StreamTransport : RadioTransport {
    private val decoder = FrameDecoder { log -> onLogText?.invoke(log) }
    private val ready = ArrayDeque<ByteArray>()
    /** Debug log text the radio prints between frames. */
    var onLogText: ((String) -> Unit)? = null
    protected abstract val input: InputStream
    protected abstract val output: OutputStream

    override suspend fun send(toRadio: ByteArray) = withContext(Dispatchers.IO) {
        try { synchronized(this@StreamTransport) { output.write(Framing.encode(toRadio)); output.flush() } }
        catch (e: IOException) { throw TransportClosedException("write failed: ${e.message}", e) }
    }

    override suspend fun receive(): ByteArray = withContext(Dispatchers.IO) {
        val buf = ByteArray(1024)
        while (ready.isEmpty()) {
            val n = try { input.read(buf) } catch (e: IOException) { throw TransportClosedException("read failed: ${e.message}", e) }
            if (n < 0) throw TransportClosedException("radio closed the link")
            ready.addAll(decoder.push(buf.copyOf(n)))
        }
        ready.removeFirst()
    }
}

class TcpTransport(private val host: String, private val port: Int = 4403, private val connectTimeoutMs: Int = 5000) : StreamTransport() {
    override val label = "tcp $host:$port"
    private var socket: Socket? = null
    override val input: InputStream get() = socket?.getInputStream() ?: throw TransportClosedException("not open")
    override val output: OutputStream get() = socket?.getOutputStream() ?: throw TransportClosedException("not open")

    override suspend fun open() = withContext(Dispatchers.IO) {
        val s = Socket()
        try { s.tcpNoDelay = true; s.connect(InetSocketAddress(host, port), connectTimeoutMs) }
        catch (e: IOException) { s.close(); throw TransportClosedException("can't reach $host:$port: ${e.message}", e) }
        socket = s
    }

    override fun close() { try { socket?.close() } catch (_: IOException) {} ; socket = null }
}
