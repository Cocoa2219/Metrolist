package com.metrolist.relay

import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RelayTest {
    private val roomA = ByteArray(ROOM_ID_BYTES) { 1 }
    private val roomB = ByteArray(ROOM_ID_BYTES) { 2 }

    private suspend fun DefaultClientWebSocketSession.next(): ByteArray =
        withTimeout(5_000) { (incoming.receive() as Frame.Binary).readBytes() }

    private suspend fun DefaultClientWebSocketSession.nextOrNull(): ByteArray? =
        runCatching { kotlinx.coroutines.withTimeout(300) { (incoming.receive() as Frame.Binary).readBytes() } }.getOrNull()

    private suspend fun DefaultClientWebSocketSession.hello(room: ByteArray, id: String) =
        send(Frame.Binary(true, room + id.encodeToByteArray()))

    private fun send(to: String, blob: ByteArray) =
        Frame.Binary(true, byteArrayOf(to.length.toByte()) + to.encodeToByteArray() + blob)

    @Test
    fun routesWithinARoomOnly() =
        testApplication {
            application { relay(RelayLimits(maxDevicesPerRoom = 2)) }
            val client = createClient { install(WebSockets) }
            val a = client.webSocketSession("/connect").apply { hello(roomA, "a") }
            val b = client.webSocketSession("/connect").apply { hello(roomA, "b") }
            val other = client.webSocketSession("/connect").apply { hello(roomB, "c") }

            assertArrayEquals(byteArrayOf(TYPE_JOINED) + "b".encodeToByteArray(), a.next())
            assertArrayEquals(byteArrayOf(TYPE_JOINED) + "a".encodeToByteArray(), b.next())

            a.send(send("b", byteArrayOf(9, 8, 7)))
            assertArrayEquals(byteArrayOf(TYPE_DELIVER, 1) + "a".encodeToByteArray() + byteArrayOf(9, 8, 7), b.next())

            b.send(send("", byteArrayOf(5)))
            assertArrayEquals(byteArrayOf(TYPE_DELIVER, 1) + "b".encodeToByteArray() + byteArrayOf(5), a.next())
            assertNull(other.nextOrNull())

            // Room holds two devices; a third is turned away.
            val full = client.webSocketSession("/connect").apply { hello(roomA, "d") }
            assertNull(full.nextOrNull())
            assertEquals(null, a.nextOrNull())

            b.close()
            assertArrayEquals(byteArrayOf(TYPE_LEFT) + "b".encodeToByteArray(), a.next())
        }
}
