package com.metrolist.music.playback

import com.metrolist.innertube.YouTube
import com.metrolist.music.models.MediaMetadata
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// What is kept of the videos that were split into songs, and where their songs are looked for.

/** [written] is what the user said about a video's songs; an empty list says that it is one track. */
@Serializable
data class StoredTracklists(
    val written: Map<String, List<TracklistEntry>> = emptyMap(),
    val videos: Map<String, StoredVideo> = emptyMap(),
) {
    fun toJson(): String = json.encodeToString(this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun ofJson(text: String): StoredTracklists = json.decodeFromString(text)
    }
}

/** What the songs of a video do not tell of it. */
@Serializable
data class StoredVideo(val title: String, val channel: String?, val channelId: String?, val artworkUrl: String?, val seconds: Int, val isVideo: Boolean) {
    fun toMediaMetadata(id: String): MediaMetadata =
        MediaMetadata(
            id = id,
            title = title,
            artists = listOfNotNull(channel?.let { MediaMetadata.Artist(channelId, it) }),
            duration = seconds,
            thumbnailUrl = artworkUrl,
            musicVideoType = if (isVideo) "MUSIC_VIDEO_TYPE_UGC" else null,
        )
}

/** The songs the description of the video [videoId], or else a comment, times. */
suspend fun findTracklist(videoId: String, seconds: Int): List<TracklistEntry> =
    (
        YouTube.description(videoId).getOrThrow()?.let { parseTracklist(it, seconds) }
            ?: YouTube.commentsPage(videoId).getOrThrow().comments
                .mapNotNull { comment -> comment.properties?.content?.content?.let { parseTracklist(it, seconds) } }
                .maxByOrNull { it.size }
    ).orEmpty()
