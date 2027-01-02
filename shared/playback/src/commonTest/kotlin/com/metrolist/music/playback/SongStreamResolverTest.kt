package com.metrolist.music.playback

import com.metrolist.extraction.InnerTubeXPlayer
import com.metrolist.innertube.models.response.PlayerResponse
import kotlin.test.Test
import kotlin.test.assertEquals

class SongStreamResolverTest {
    private fun playback(mimeType: String) =
        InnerTubeXPlayer.PlaybackData(
            audioConfig = PlayerResponse.PlayerConfig.AudioConfig(loudnessDb = -3.5, perceptualLoudnessDb = -4.0),
            videoDetails = null,
            playbackTracking = null,
            format =
                PlayerResponse.StreamingData.Format(
                    itag = 251,
                    url = null,
                    mimeType = mimeType,
                    bitrate = 140_000,
                    width = null,
                    height = null,
                    contentLength = null,
                    quality = "tiny",
                    fps = null,
                    qualityLabel = null,
                    averageBitrate = null,
                    audioQuality = null,
                    approxDurationMs = null,
                    audioSampleRate = 48_000,
                    audioChannels = 2,
                    loudnessDb = null,
                    lastModified = null,
                    signatureCipher = null,
                    cipher = null,
                    audioTrack = null,
                ),
            streamUrl = "https://example.com/stream",
            streamExpiresInSeconds = 60,
            streamClient = "WEB_REMIX",
            streamHeaders = mapOf("User-Agent" to "test"),
            requireBoundedRange = true,
            rangeChunkSizeBytes = 1024,
            useRangeChunks = true,
        )

    @Test
    fun `format entity splits the mime type from its codecs`() {
        val entity = playback("audio/webm; codecs=\"opus\"").toFormatEntity("id", contentLength = 42)

        assertEquals("audio/webm", entity.mimeType)
        assertEquals("opus", entity.codecs)
        assertEquals(251, entity.itag)
        assertEquals(48_000, entity.sampleRate)
        assertEquals(42, entity.contentLength)
        assertEquals(-3.5, entity.loudnessDb)
        assertEquals(-4.0, entity.perceptualLoudnessDb)
    }

    @Test
    fun `format entity has empty codecs when the mime type names none`() {
        assertEquals("", playback("audio/mp4").toFormatEntity("id", contentLength = 1).codecs)
    }

    @Test
    fun `remember caches the stream under the given url`() {
        val resolver = SongStreamResolver { null }
        val playback = playback("audio/mp4")

        val stream = resolver.remember("id", playback, resolver.cache.generation("id"), url = "https://example.com/ranged")

        assertEquals("https://example.com/ranged", stream.url)
        assertEquals(true, stream.requireBoundedRange)
        assertEquals(stream, resolver.cache["id"])
    }

    @Test
    fun `remember does not cache a stream that was invalidated while it resolved`() {
        val resolver = SongStreamResolver { null }
        val generation = resolver.cache.generation("id")
        resolver.cache.invalidate("id")

        resolver.remember("id", playback("audio/mp4"), generation)

        assertEquals(null, resolver.cache["id"])
    }
}
