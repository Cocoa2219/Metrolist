package com.metrolist.music.ios

import com.metrolist.innertube.YouTube
import com.metrolist.music.core.toEpochMillisUtc
import com.metrolist.music.models.isSongInVideo
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.models.youTubeId
import com.metrolist.music.playback.IosPlayer
import com.metrolist.music.playback.IosPlayerController
import kotlinx.coroutines.flow.first

// The song details sheet: what the library and the stored stream know about one song.

/**
 * [item] is the stored song, null when the library does not have it. Dates are the database's
 * wall-clock times read as UTC milliseconds; null when it never happened.
 */
data class SongDetails(
    val item: Item?,
    val playCount: Int,
    val lastPlayedMillis: Long?,
    val addedMillis: Long?,
    val likedMillis: Long?,
    val format: SongFormat?,
    val isCached: Boolean,
)

/** The stream last resolved for a song, as the player or a download stored it. */
data class SongFormat(
    val mimeType: String,
    val codecs: String,
    val bitrate: Int,
    val sampleRate: Int?,
    val loudnessDb: Double?,
    val sizeBytes: Long,
)

@Throws(Throwable::class)
suspend fun songDetails(id: String): SongDetails {
    val database = SharedDependencies.database
    val song = database.getSongById(id)
    val format = if (isSongInVideo(id)) database.format(youTubeId(id)).first() else song?.format
    return SongDetails(
        item = song?.toItem(),
        playCount = database.getEventCountForSong(id),
        lastPlayedMillis = database.getLastPlayedForSong(id),
        addedMillis = song?.song?.inLibrary?.toEpochMillisUtc(),
        likedMillis = song?.song?.takeIf { it.liked }?.likedDate?.toEpochMillisUtc(),
        format = format?.let { SongFormat(it.mimeType, it.codecs, it.bitrate, it.sampleRate, it.loudnessDb, it.contentLength) },
        isCached = IosPlayer.isCached(id),
    )
}

/** Android's Refetch: the song's title, artists, album and artwork again from YouTube Music. False when there was nothing to update. */
@Throws(Throwable::class)
suspend fun refetchSong(id: String): Boolean {
    // YouTube Music knows nothing of a part of a video.
    if (isSongInVideo(id)) return false
    val database = SharedDependencies.database
    val song = database.getSongById(id) ?: return false
    val fresh = YouTube.queue(listOf(id)).getOrThrow().firstOrNull() ?: return false
    database.withTransaction { update(song, fresh.toMediaMetadata()) }
    database.getSongById(id)?.let { IosPlayerController.refreshSongMetadata(it) }
    return true
}
