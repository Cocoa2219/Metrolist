package com.metrolist.music.playback

import com.metrolist.extraction.CachedStreamUrl
import com.metrolist.extraction.InnerTubeXPlayer
import com.metrolist.extraction.StreamUrlCache
import com.metrolist.innertubex.extraction.AudioQuality as InnerTubeXAudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.music.constants.AudioQuality
import com.metrolist.music.db.entities.FormatEntity
import com.metrolist.music.db.entities.SongEntity

/** Resolves the stream of a song; [songEntity] supplies the stored song whose flags steer the extraction. */
class SongStreamResolver(
    private val songEntity: suspend (mediaId: String) -> SongEntity?,
) {
    val cache = StreamUrlCache()

    suspend fun resolve(
        mediaId: String,
        audioQuality: AudioQuality,
        isMetered: Boolean,
        allowBoundedRange: Boolean = true,
        innerTubeQuality: InnerTubeXAudioQuality = streamAudioQuality(audioQuality, isMetered),
    ): Result<InnerTubeXPlayer.PlaybackData> {
        val song = songEntity(mediaId)
        return InnerTubeXPlayer.playerResponseForPlayback(
            mediaId,
            audioQuality = innerTubeQuality,
            contentHints = ContentHints(
                isExplicit = song?.explicit,
                isUploaded = song?.isUploaded,
            ),
            allowBoundedRange = allowBoundedRange,
        )
    }

    /**
     * Caches [playback] under [url] unless the entry was invalidated after [expectedGeneration] was read,
     * and returns the stream either way.
     */
    fun remember(
        mediaId: String,
        playback: InnerTubeXPlayer.PlaybackData,
        expectedGeneration: Long,
        url: String = playback.streamUrl,
    ): CachedStreamUrl {
        cache.put(
            mediaId = mediaId,
            url = url,
            requestHeaders = playback.streamHeaders,
            clientName = playback.streamClient,
            expiresInSeconds = playback.streamExpiresInSeconds,
            requireBoundedRange = playback.requireBoundedRange,
            rangeChunkSizeBytes = playback.rangeChunkSizeBytes,
            useRangeChunks = playback.useRangeChunks,
            expectedGeneration = expectedGeneration,
        )
        return CachedStreamUrl(
            url = url,
            requestHeaders = playback.streamHeaders,
            clientName = playback.streamClient,
            requireBoundedRange = playback.requireBoundedRange,
            rangeChunkSizeBytes = playback.rangeChunkSizeBytes,
            useRangeChunks = playback.useRangeChunks,
        )
    }
}

fun InnerTubeXPlayer.PlaybackData.toFormatEntity(
    mediaId: String,
    contentLength: Long,
) = FormatEntity(
    id = mediaId,
    itag = format.itag,
    mimeType = format.mimeType.substringBefore(";"),
    codecs =
        format.mimeType
            .substringAfter("codecs=", missingDelimiterValue = "")
            .substringBefore(";")
            .trim()
            .removeSurrounding("\""),
    bitrate = format.bitrate,
    sampleRate = format.audioSampleRate,
    contentLength = contentLength,
    loudnessDb = audioConfig?.loudnessDb,
    perceptualLoudnessDb = audioConfig?.perceptualLoudnessDb,
    playbackUrl = playbackTracking?.videostatsPlaybackUrl?.baseUrl,
)
