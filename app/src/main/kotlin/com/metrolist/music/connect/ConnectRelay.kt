/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.currentCoroutineContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import timber.log.Timber
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** A byte stream to one peer: a LAN socket or a virtual stream through the relay. */
internal interface ConnectLink : Closeable {
    val input: InputStream
    val output: OutputStream
    val viaRelay: Boolean

    /** 0 waits forever; otherwise a read throws [SocketTimeoutException] after this long. */
    var readTimeoutMs: Int
}

internal class SocketLink(
    private val socket: Socket,
) : ConnectLink {
    override val input: InputStream = socket.getInputStream()
    override val output: OutputStream = socket.getOutputStream()
    override val viaRelay = false
    override var readTimeoutMs: Int
        get() = socket.soTimeout
        set(value) {
            socket.soTimeout = value
        }

    override fun close() = socket.close()
}

/**
 * One peer's stream over the relay. Every flush of [output] becomes one relay message, and an empty
 * message means "closed", since real frames are never empty.
 */
internal class RelayLink(
    private val sendBlob: (ByteArray) -> Boolean,
    private val onClosed: (RelayLink) -> Unit,
) : ConnectLink {
    private val queue = LinkedBlockingQueue<ByteArray>()

    @Volatile private var closed = false
    private var chunk = ByteArray(0)
    private var offset = 0

    override val viaRelay = true

    @Volatile override var readTimeoutMs = 0

    fun deliver(blob: ByteArray) {
        if (blob.isEmpty()) finish(notifyPeer = false) else queue.put(blob)
    }

    override val input =
        object : InputStream() {
            override fun read(): Int {
                val one = ByteArray(1)
                return if (read(one, 0, 1) == -1) -1 else one[0].toInt() and 0xFF
            }

            override fun read(
                b: ByteArray,
                off: Int,
                len: Int,
            ): Int {
                if (len == 0) return 0
                if (offset >= chunk.size) {
                    val timeout = readTimeoutMs
                    val next =
                        (if (timeout > 0) queue.poll(timeout.toLong(), TimeUnit.MILLISECONDS) else queue.take())
                            ?: throw SocketTimeoutException()
                    if (next === EOF) {
                        queue.put(EOF)
                        return -1
                    }
                    chunk = next
                    offset = 0
                }
                val count = minOf(len, chunk.size - offset)
                chunk.copyInto(b, off, offset, offset + count)
                offset += count
                return count
            }
        }

    override val output =
        object : OutputStream() {
            private val buffer = ByteArrayOutputStream()

            override fun write(b: Int) = buffer.write(b)

            override fun write(
                b: ByteArray,
                off: Int,
                len: Int,
            ) = buffer.write(b, off, len)

            override fun flush() {
                if (closed) throw IOException("Relay link closed")
                if (buffer.size() == 0) return
                if (!sendBlob(buffer.toByteArray())) throw IOException("Relay unavailable")
                buffer.reset()
            }
        }

    override fun close() = finish(notifyPeer = true)

    private fun finish(notifyPeer: Boolean) {
        if (closed) return
        closed = true
        if (notifyPeer) sendBlob(ByteArray(0))
        queue.put(EOF)
        onClosed(this)
    }

    private companion object {
        val EOF = ByteArray(0)
    }
}

/**
 * Keeps one WebSocket to a self-hosted relay, reconnecting with backoff. See connect-relay/Relay.kt
 * for the wire format; everything carried in blobs is already end-to-end encrypted.
 */
internal class RelayClient(
    private val url: String,
    private val roomId: ByteArray,
    private val deviceId: String,
    private val onJoined: (String) -> Unit,
    private val onLeft: (String) -> Unit,
    private val onDeliver: (String, ByteArray) -> Unit,
    private val onDisconnected: () -> Unit,
) {
    private val http = OkHttpClient.Builder().pingInterval(30, TimeUnit.SECONDS).build()

    @Volatile private var socket: WebSocket? = null

    fun send(
        to: String,
        blob: ByteArray,
    ): Boolean {
        val target = to.encodeToByteArray()
        return socket?.send((byteArrayOf(target.size.toByte()) + target + blob).toByteString()) ?: false
    }

    /** Runs until cancelled. */
    suspend fun run() {
        var backoffMs = 2_000L
        try {
            while (currentCoroutineContext().isActive) {
                val closed = CompletableDeferred<Unit>()
                val ws =
                    http.newWebSocket(
                        Request.Builder().url(url).build(),
                        object : WebSocketListener() {
                            override fun onOpen(
                                webSocket: WebSocket,
                                response: Response,
                            ) {
                                webSocket.send((roomId + deviceId.encodeToByteArray()).toByteString())
                                socket = webSocket
                                backoffMs = 2_000L
                            }

                            override fun onMessage(
                                webSocket: WebSocket,
                                bytes: ByteString,
                            ) {
                                val data = bytes.toByteArray()
                                when (data.firstOrNull()) {
                                    TYPE_JOINED -> onJoined(data.copyOfRange(1, data.size).decodeToString())
                                    TYPE_LEFT -> onLeft(data.copyOfRange(1, data.size).decodeToString())
                                    TYPE_DELIVER -> {
                                        val fromLength = data.getOrNull(1)?.toInt()?.and(0xFF) ?: return
                                        if (data.size < 2 + fromLength) return
                                        val from = data.copyOfRange(2, 2 + fromLength).decodeToString()
                                        onDeliver(from, data.copyOfRange(2 + fromLength, data.size))
                                    }
                                }
                            }

                            override fun onClosed(
                                webSocket: WebSocket,
                                code: Int,
                                reason: String,
                            ) {
                                closed.complete(Unit)
                            }

                            override fun onFailure(
                                webSocket: WebSocket,
                                t: Throwable,
                                response: Response?,
                            ) {
                                Timber.tag("ConnectRelay").d(t, "Relay connection failed")
                                closed.complete(Unit)
                            }
                        },
                    )
                try {
                    closed.await()
                } finally {
                    socket = null
                    ws.cancel()
                    onDisconnected()
                }
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
            }
        } finally {
            http.dispatcher.executorService.shutdown()
        }
    }

    companion object {
        private const val TYPE_JOINED: Byte = 1
        private const val TYPE_LEFT: Byte = 2
        private const val TYPE_DELIVER: Byte = 3

        /** Same on every device signed into one account; the relay only ever sees this hash. */
        fun roomId(dataSyncId: String): ByteArray =
            MessageDigest.getInstance("SHA-256").digest("metrolist-connect-v1$dataSyncId".encodeToByteArray())
    }
}
