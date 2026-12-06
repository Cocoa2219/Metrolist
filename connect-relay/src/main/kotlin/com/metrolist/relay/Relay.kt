/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.relay

import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

/*
 * Wire format, all binary WebSocket frames:
 *   client -> relay, first frame:  HELLO   = room id (32 bytes) + device id (UTF-8, 1..64 bytes)
 *   client -> relay, then:         SEND    = to length (1 byte) + to (UTF-8, empty = everyone) + blob
 *   relay -> client:               JOINED  = 1 + device id
 *                                  LEFT    = 2 + device id
 *                                  DELIVER = 3 + from length (1 byte) + from + blob
 * Blobs are end-to-end encrypted by the devices; the relay only routes them.
 */
const val TYPE_JOINED: Byte = 1
const val TYPE_LEFT: Byte = 2
const val TYPE_DELIVER: Byte = 3
const val ROOM_ID_BYTES = 32

class RelayLimits(
    val maxDevicesPerRoom: Int = 16,
    val maxFrameBytes: Int = 64 * 1024,
    val maxMessagesPerSecond: Int = 50,
    val maxConnectionsPerIp: Int = 20,
)

fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    embeddedServer(CIO, port = port) { relay() }.start(wait = true)
}

fun Application.relay(limits: RelayLimits = RelayLimits()) {
    val rooms = ConcurrentHashMap<String, ConcurrentHashMap<String, DefaultWebSocketServerSession>>()
    val connectionsPerIp = ConcurrentHashMap<String, AtomicInteger>()
    // Behind Caddy the peer address is the proxy, so trust its X-Forwarded-For only when told to.
    val trustProxy = System.getenv("TRUST_PROXY") == "true"

    install(WebSockets) {
        pingPeriod = 30.seconds
        timeout = 90.seconds
        maxFrameSize = limits.maxFrameBytes + 128L
    }

    routing {
        get("/health") { call.respondText("ok") }

        webSocket("/connect") {
            val ip =
                call.request.headers["X-Forwarded-For"]?.substringBefore(',')?.trim()?.takeIf { trustProxy }
                    ?: call.request.local.remoteAddress
            val ipCount = connectionsPerIp.computeIfAbsent(ip) { AtomicInteger() }
            if (ipCount.incrementAndGet() > limits.maxConnectionsPerIp) {
                ipCount.decrementAndGet()
                close(CloseReason(CloseReason.Codes.TRY_AGAIN_LATER, "Too many connections"))
                return@webSocket
            }
            try {
                val hello = withTimeoutOrNull(10.seconds) { incoming.receive() as? Frame.Binary }?.readBytes()
                if (hello == null || hello.size !in ROOM_ID_BYTES + 1..ROOM_ID_BYTES + 64) {
                    close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Bad hello"))
                    return@webSocket
                }
                val roomId = hello.copyOfRange(0, ROOM_ID_BYTES).toHex()
                val deviceId = hello.copyOfRange(ROOM_ID_BYTES, hello.size).decodeToString()
                val room = rooms.computeIfAbsent(roomId) { ConcurrentHashMap() }
                if (!room.containsKey(deviceId) && room.size >= limits.maxDevicesPerRoom) {
                    close(CloseReason(CloseReason.Codes.TRY_AGAIN_LATER, "Room full"))
                    return@webSocket
                }
                room.put(deviceId, this)?.close(CloseReason(CloseReason.Codes.NORMAL, "Replaced"))
                room.forEach { (id, peer) ->
                    if (id == deviceId) return@forEach
                    peer.outgoing.trySend(Frame.Binary(true, byteArrayOf(TYPE_JOINED) + deviceId.encodeToByteArray()))
                    outgoing.trySend(Frame.Binary(true, byteArrayOf(TYPE_JOINED) + id.encodeToByteArray()))
                }
                try {
                    forward(room, deviceId, limits)
                } finally {
                    if (room.remove(deviceId, this)) {
                        room.values.forEach {
                            it.outgoing.trySend(Frame.Binary(true, byteArrayOf(TYPE_LEFT) + deviceId.encodeToByteArray()))
                        }
                    }
                    rooms.computeIfPresent(roomId) { _, devices -> devices.takeIf { it.isNotEmpty() } }
                }
            } finally {
                ipCount.decrementAndGet()
                connectionsPerIp.computeIfPresent(ip) { _, count -> count.takeIf { it.get() > 0 } }
            }
        }
    }
}

private suspend fun DefaultWebSocketServerSession.forward(
    room: Map<String, DefaultWebSocketServerSession>,
    deviceId: String,
    limits: RelayLimits,
) {
    val from = deviceId.encodeToByteArray()
    var windowStart = System.currentTimeMillis()
    var inWindow = 0
    try {
        for (frame in incoming) {
            if (frame !is Frame.Binary) continue
            val now = System.currentTimeMillis()
            if (now - windowStart >= 1000) {
                windowStart = now
                inWindow = 0
            }
            if (++inWindow > limits.maxMessagesPerSecond) {
                close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Rate limited"))
                return
            }
            val data = frame.readBytes()
            val toLength = data.firstOrNull()?.toInt()?.and(0xFF) ?: continue
            if (data.size < 1 + toLength || data.size - 1 - toLength > limits.maxFrameBytes) continue
            val to = data.copyOfRange(1, 1 + toLength).decodeToString()
            val out = byteArrayOf(TYPE_DELIVER, from.size.toByte()) + from + data.copyOfRange(1 + toLength, data.size)
            val targets = if (to.isEmpty()) room.filterKeys { it != deviceId }.values else listOfNotNull(room[to])
            // A peer that can't keep up loses frames; its keepalive will notice and it reconnects.
            targets.forEach { it.outgoing.trySend(Frame.Binary(true, out)) }
        }
    } catch (_: ClosedReceiveChannelException) {
    }
}

private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
