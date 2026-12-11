package com.metrolist.music.listentogether

import com.metrolist.music.listentogether.proto.Envelope
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
