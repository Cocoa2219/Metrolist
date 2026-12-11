package com.metrolist.music.ios

import com.metrolist.music.playback.IosPlayer
import com.metrolist.music.playback.PlayerTrack
import com.metrolist.music.playback.SampleMode

// Queue entry points that take browse items, so Swift never builds a PlayerTrack itself.

private fun Item.toTrack() =
    PlayerTrack(id, title, artist ?: subtitle, thumbnail, durationSeconds.toDouble(), artistId, album, albumId, isExplicit, metadata)

private fun List<Item>.toTracks() = filter { it.kind == ItemKind.SONG }.map { it.toTrack() }

/** Replaces the queue with the songs among [items] and plays the one at [startIndex] (an index into [items]). */
fun playItems(items: List<Item>, startIndex: Int) {
    val songs = items.filter { it.kind == ItemKind.SONG }
    val start = songs.indexOf(items.getOrNull(startIndex)).coerceAtLeast(0)
    // ponytail: no radio continuation for live queues yet; it arrives with the shared queue logic.
    val autoplay = if (SampleMode.isEnabled) SampleData.autoplayAfter(songs).toTracks() else emptyList()
    IosPlayer.play(songs.toTracks(), start, autoplay)
}

fun playItemsNext(items: List<Item>) = IosPlayer.playNext(items.toTracks())

fun addItemsToQueue(items: List<Item>) = IosPlayer.addToQueue(items.toTracks())

/** A queued track as a browse item, for the shared item menus. */
fun itemOf(track: PlayerTrack): Item =
    Item(
        track.id, ItemKind.SONG, track.title, track.artist, track.artworkUrl, track.isExplicit,
        durationSeconds = track.durationSeconds.toInt(),
        artist = track.artist,
        artistId = track.artistId,
        album = track.album,
        albumId = track.albumId,
        metadata = track.metadata,
    )
