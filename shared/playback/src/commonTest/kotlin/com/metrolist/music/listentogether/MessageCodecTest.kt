package com.metrolist.music.listentogether

import com.metrolist.music.listentogether.proto.Envelope
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.toByteString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MessageCodecTest {
    private val codec = MessageCodec(compressionEnabled = true)

    @Test
    fun `playback timing fields survive a protobuf round trip`() {
        val action =
            PlaybackActionPayload(
                action = PlaybackActions.PLAY,
                trackId = "track",
                position = 1_234L,
                serverTime = 9_000L,
                revision = 12L,
                capturedAtServerTime = 8_950L,
            )

        val (type, payload) = codec.decode(codec.encode(MessageTypes.PLAYBACK_ACTION, action))
        val decoded = codec.decodePayload(MessageTypes.SYNC_PLAYBACK, payload) as PlaybackActionPayload

        assertEquals(MessageTypes.PLAYBACK_ACTION, type)
        assertEquals(action.action, decoded.action)
        assertEquals(action.track_id, decoded.track_id)
        assertEquals(action.position, decoded.position)
        assertEquals(action.server_time, decoded.server_time)
        assertEquals(action.revision, decoded.revision)
        assertEquals(action.captured_at_server_time, decoded.captured_at_server_time)
    }

    @Test
    fun `timestamped ping is encoded and pong is decoded`() {
        val ping = PingPayload(clientTime = 1_000L, sequence = 3L)
        val (_, pingBytes) = codec.decode(codec.encode(MessageTypes.PING, ping))
        val encodedPing = PingPayload.ADAPTER.decode(pingBytes)
        assertEquals(1_000L, encodedPing.client_time)
        assertEquals(3L, encodedPing.sequence)

        val pong =
            PongPayload(
                client_time = 1_000L,
                server_receive_time = 10_000L,
                server_send_time = 10_001L,
                sequence = 3L,
            )
        val envelope = Envelope(type = MessageTypes.PONG, payload = pong.encode().toByteString())
        val (type, pongBytes) = codec.decode(envelope.encode())
        val decoded = codec.decodePayload(type, pongBytes) as PongPayload

        assertEquals(pong, decoded)
        assertTrue(decoded.server_send_time >= decoded.server_receive_time)
    }

    @Test
    fun `large payloads are gzipped and survive a round trip`() {
        val track = TrackInfo(id = "track", title = "title", artist = "artist", duration = 1_000L)
        val action = PlaybackActionPayload(action = PlaybackActions.SYNC_QUEUE, queue = List(50) { track })

        val encoded = codec.encode(MessageTypes.PLAYBACK_ACTION, action)
        val (_, payload) = codec.decode(encoded)

        assertTrue(Envelope.ADAPTER.decode(encoded).compressed)
        assertEquals(action, codec.decodePayload(MessageTypes.SYNC_PLAYBACK, payload))
    }

    @Test
    fun `payload gzipped by another implementation is inflated`() {
        val gzipped = "1f8b08000000000002ffcbc92c2e49cd5328c94f4f2dc9482d02004aff62ab0f000000".decodeHex()
        val envelope = Envelope(type = MessageTypes.ERROR, payload = gzipped, compressed = true)

        val (_, payload) = codec.decode(envelope.encode())

        assertEquals("listen together", payload.decodeToString())
    }
}
