package com.metrolist.music.listentogether

import com.metrolist.music.listentogether.proto.Envelope
import com.squareup.wire.Message
import okio.ByteString.Companion.toByteString
import timber.log.Timber
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class MessageCodec(
    var compressionEnabled: Boolean = false,
) {
    companion object {
        private const val COMPRESSION_THRESHOLD = 100
    }

    fun encode(
        messageType: String,
        payload: Message<*, *>?,
    ): ByteArray {
        var payloadBytes = payload?.encode() ?: byteArrayOf()
        var compressed = false
        if (compressionEnabled && payloadBytes.size > COMPRESSION_THRESHOLD) {
            val compressedBytes = compress(payloadBytes)
            if (compressedBytes.size < payloadBytes.size) {
                payloadBytes = compressedBytes
                compressed = true
            }
        }

        return Envelope(type = messageType, payload = payloadBytes.toByteString(), compressed = compressed).encode()
    }

    fun decode(data: ByteArray): Pair<String, ByteArray> {
        val envelope = Envelope.ADAPTER.decode(data)
        val payload = envelope.payload.toByteArray()
        return envelope.type to if (envelope.compressed) decompress(payload) ?: payload else payload
    }

    fun decodePayload(
        messageType: String,
        payload: ByteArray,
    ): Message<*, *>? {
        if (payload.isEmpty()) return null
        return when (messageType) {
            MessageTypes.ROOM_CREATED -> RoomCreatedPayload.ADAPTER.decode(payload)
            MessageTypes.JOIN_REQUEST -> JoinRequestPayload.ADAPTER.decode(payload)
            MessageTypes.JOIN_APPROVED -> JoinApprovedPayload.ADAPTER.decode(payload)
            MessageTypes.JOIN_REJECTED -> JoinRejectedPayload.ADAPTER.decode(payload)
            MessageTypes.USER_JOINED -> UserJoinedPayload.ADAPTER.decode(payload)
            MessageTypes.USER_LEFT -> UserLeftPayload.ADAPTER.decode(payload)
            MessageTypes.SYNC_PLAYBACK -> PlaybackActionPayload.ADAPTER.decode(payload)
            MessageTypes.BUFFER_WAIT -> BufferWaitPayload.ADAPTER.decode(payload)
            MessageTypes.BUFFER_COMPLETE -> BufferCompletePayload.ADAPTER.decode(payload)
            MessageTypes.ERROR -> ErrorPayload.ADAPTER.decode(payload)
            MessageTypes.HOST_CHANGED -> HostChangedPayload.ADAPTER.decode(payload)
            MessageTypes.KICKED -> KickedPayload.ADAPTER.decode(payload)
            MessageTypes.SYNC_STATE -> SyncStatePayload.ADAPTER.decode(payload)
            MessageTypes.PONG -> PongPayload.ADAPTER.decode(payload)
            MessageTypes.RECONNECTED -> ReconnectedPayload.ADAPTER.decode(payload)
            MessageTypes.USER_RECONNECTED -> UserReconnectedPayload.ADAPTER.decode(payload)
            MessageTypes.USER_DISCONNECTED -> UserDisconnectedPayload.ADAPTER.decode(payload)
            MessageTypes.SUGGESTION_RECEIVED -> SuggestionReceivedPayload.ADAPTER.decode(payload)
            MessageTypes.SUGGESTION_APPROVED -> SuggestionApprovedPayload.ADAPTER.decode(payload)
            MessageTypes.SUGGESTION_REJECTED -> SuggestionRejectedPayload.ADAPTER.decode(payload)
            else -> null
        }
    }

    private fun compress(data: ByteArray): ByteArray =
        ByteArrayOutputStream().use { output ->
            GZIPOutputStream(output).use { it.write(data) }
            output.toByteArray()
        }

    private fun decompress(data: ByteArray): ByteArray? =
        try {
            GZIPInputStream(ByteArrayInputStream(data)).use { it.readBytes() }
        } catch (error: Exception) {
            Timber.e(error, "Failed to decompress Listen Together payload")
            null
        }
}
