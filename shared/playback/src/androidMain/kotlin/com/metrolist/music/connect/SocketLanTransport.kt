/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class SocketEndpoint(
    val address: InetSocketAddress,
) : LanEndpoint

class SocketLink(
    private val socket: Socket,
) : ConnectLink {
    private val input = DataInputStream(socket.getInputStream().buffered())
    private val output = socket.getOutputStream()

    override val viaRelay = false

    override suspend fun readFrame(timeoutMs: Long): ByteArray {
        socket.soTimeout = timeoutMs.toInt()
        var size = 0
        var shift = 0
        while (true) {
            val byte = input.read()
            if (byte == -1) throw EOFException()
            size = size or ((byte and 0x7F) shl shift)
            if (byte and 0x80 == 0) break
            shift += 7
            if (shift > 28) throw IOException("Malformed frame length")
        }
        if (size !in 0..MAX_FRAME_BYTES) throw IOException("Frame too large: $size")
        return ByteArray(size).also(input::readFully)
    }

    override suspend fun writeFrame(bytes: ByteArray) {
        output.write(lengthDelimited(bytes))
        output.flush()
    }

    override fun close() = socket.close()
}

class SocketLanTransport : LanTransport {
    @Volatile private var server: ServerSocket? = null

    override suspend fun listen(onAccept: (ConnectLink) -> Unit): Int {
        val server = ServerSocket(0).also { this.server = it }
        thread(name = "connect-accept", isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                runCatching { SocketLink(socket) }.onSuccess(onAccept)
            }
        }
        return server.localPort
    }

    override suspend fun dial(
        endpoint: LanEndpoint,
        timeoutMs: Long,
    ): ConnectLink {
        val socket = Socket()
        try {
            socket.connect((endpoint as SocketEndpoint).address, timeoutMs.toInt())
        } catch (e: IOException) {
            socket.close()
            throw e
        }
        return SocketLink(socket)
    }

    override fun close() {
        server?.close()
        server = null
    }
}
