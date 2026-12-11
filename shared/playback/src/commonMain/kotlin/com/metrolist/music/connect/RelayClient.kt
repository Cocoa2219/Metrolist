/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import co.touchlab.kermit.Logger
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.Frame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okio.ByteString.Companion.encodeUtf8
import kotlin.concurrent.Volatile

/** A client with the WebSockets plugin; the ping interval and the connect timeout apply where the engine has them. */
internal expect fun webSocketClient(
    pingIntervalMs: Long,
    connectTimeoutMs: Long = 10_000L,
): HttpClient

/**
 * Keeps one WebSocket to a self-hosted relay, reconnecting with backoff. See connect-relay/Relay.kt
 * for the wire format; everything carried in blobs is already end-to-end encrypted.
 */
class RelayClient(
    private val url: String,
    private val roomId: ByteArray,
    private val deviceId: String,
    private val onJoined: (String) -> Unit,
    private val onLeft: (String) -> Unit,
    private val onDeliver: (String, ByteArray) -> Unit,
    private val onDisconnected: () -> Unit,
) {
    @Volatile private var outbound: Channel<ByteArray>? = null

    /** Queues [blob] for [to] without waiting; false when the relay is not connected. */
    fun send(
        to: String,
        blob: ByteArray,
    ): Boolean {
        val target = to.encodeToByteArray()
        return outbound?.trySend(byteArrayOf(target.size.toByte()) + target + blob)?.isSuccess ?: false
    }

    /** Runs until cancelled. */
    suspend fun run() {
        val http = webSocketClient(pingIntervalMs = 30_000L)
        var backoffMs = 2_000L
        try {
            while (currentCoroutineContext().isActive) {
                val queue = Channel<ByteArray>(Channel.UNLIMITED)
                try {
                    http.webSocket(url) {
                        send(Frame.Binary(true, roomId + deviceId.encodeToByteArray()))
                        outbound = queue
                        backoffMs = 2_000L
                        val writer = launch { for (bytes in queue) send(Frame.Binary(true, bytes)) }
                        try {
                            for (frame in incoming) if (frame is Frame.Binary) dispatch(frame.data)
                        } finally {
                            writer.cancel()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.d(e, tag = "ConnectRelay") { "Relay connection failed" }
                } finally {
                    outbound = null
                    queue.close()
                    onDisconnected()
                }
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
            }
        } finally {
            http.close()
        }
    }

    private fun dispatch(data: ByteArray) {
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

    companion object {
        private const val TYPE_JOINED: Byte = 1
        private const val TYPE_LEFT: Byte = 2
        private const val TYPE_DELIVER: Byte = 3

        /** Same on every device signed into one account; the relay only ever sees this hash. */
        fun roomId(dataSyncId: String): ByteArray = "metrolist-connect-v1$dataSyncId".encodeUtf8().sha256().toByteArray()
    }
}
