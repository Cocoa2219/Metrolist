package com.metrolist.music.ios

import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.music.playback.IosPlayer
import com.metrolist.music.playback.IosPlayerController
import com.metrolist.music.playback.PlayerTrack
import com.metrolist.music.playback.SampleMode
import com.metrolist.music.playback.queues.ListQueue
import com.metrolist.music.playback.queues.YouTubeQueue
import com.metrolist.music.playback.toMediaMetadata

// Queue entry points that take browse items, so Swift never builds a PlayerTrack itself.

private fun Item.toTrack() =
    PlayerTrack(id, title, artist ?: subtitle, thumbnail, durationSeconds.toDouble(), artistId, album, albumId, isExplicit, metadata)

/** The item's own metadata when it came from the live service, else what its fields say. */
internal fun Item.toMediaMetadata() = toTrack().toMediaMetadata()

private fun List<Item>.toTracks() = filter { it.kind == ItemKind.SONG }.map { it.toTrack() }

/** Replaces the queue with the songs among [items] and plays the one at [startIndex] (an index into [items]). */
fun playItems(items: List<Item>, startIndex: Int) {
    val songs = items.filter { it.kind == ItemKind.SONG }
    val start = songs.indexOf(items.getOrNull(startIndex)).coerceAtLeast(0)
    if (SampleMode.isEnabled) return IosPlayer.play(songs.toTracks(), start, SampleData.autoplayAfter(songs).toTracks())
    val metadata = songs.map { it.toTrack().toMediaMetadata() }
    // A single song continues with its radio, as a tapped song does on Android.
    val queue = metadata.singleOrNull()?.let { YouTubeQueue(WatchEndpoint(videoId = it.id), it) } ?: ListQueue(items = metadata, startIndex = start)
    IosPlayerController.playQueue(queue)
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
        isVideo = track.metadata?.isVideoSong == true,
    )
