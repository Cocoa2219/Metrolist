package com.metrolist.music.playback

import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.RelatedSongMap
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.toMediaMetadata
import kotlinx.coroutines.flow.first

/**
 * Stores what resolving the stream of [metadata] showed about the song: the row with its artists when
 * it is missing, otherwise an unknown duration and a wrong video flag. [lengthSeconds] is the
 * duration the player response reported, used when neither the row nor [metadata] knows one.
 */
suspend fun recordResolvedSong(
    database: MusicDatabase,
    metadata: MediaMetadata,
    lengthSeconds: Int?,
) {
    val song = database.song(metadata.id).first()
    val duration =
        song?.song?.duration?.takeIf { it != -1 }
            ?: metadata.duration.takeIf { it != -1 }
            ?: lengthSeconds
            ?: -1
    if (song == null || song.orderedArtists.isEmpty()) {
        database.insert(metadata.copy(duration = duration))
    }
    if (song != null) {
        var updated = song.song
        if (updated.duration == -1) updated = updated.copy(duration = duration)
        if (updated.isVideo != metadata.isVideoSong) updated = updated.copy(isVideo = metadata.isVideoSong)
        if (updated != song.song) database.update(updated)
    }
}

/** Fetches and stores the songs related to [mediaId], which the home recommendations are built from, unless they are stored already. */
suspend fun recordRelatedSongs(
    database: MusicDatabase,
    mediaId: String,
) {
    if (database.hasRelatedSongs(mediaId)) return
    val relatedEndpoint = YouTube.next(WatchEndpoint(videoId = mediaId)).getOrNull()?.relatedEndpoint ?: return
    val relatedPage = YouTube.related(relatedEndpoint).getOrNull() ?: return
    relatedPage.songs
        .map(SongItem::toMediaMetadata)
        .onEach { database.insert(it) }
        .forEach { database.insert(RelatedSongMap(songId = mediaId, relatedSongId = it.id)) }
}
