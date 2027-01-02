package com.metrolist.music.ios

import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.music.db.entities.ArtistEntity
import com.metrolist.music.models.youTubeId
import com.metrolist.music.playback.IosPlayer
import com.metrolist.music.playback.IosPlayerController
import com.metrolist.music.playback.PlayerTrack
import com.metrolist.music.playback.queues.ListQueue
import com.metrolist.music.playback.queues.YouTubeQueue
import com.metrolist.music.playback.toMediaMetadata

// Queue entry points that take browse items, so Swift never builds a PlayerTrack itself.

private fun Item.toTrack(): PlayerTrack {
    val track = PlayerTrack(id, title, artist ?: subtitle, thumbnail, durationSeconds.toDouble(), artistId, album, albumId, isExplicit, metadata)
    // A stored item (a recent search) has lost its metadata and keeps only the flag.
    if (metadata != null || !isVideo) return track
    return track.copy(metadata = track.toMediaMetadata().copy(musicVideoType = "MUSIC_VIDEO_TYPE_OMV"))
}

/** The item's own metadata when it has one, else what its fields say. */
internal fun Item.toMediaMetadata() = toTrack().toMediaMetadata()

private fun List<Item>.toTracks() = filter { it.kind == ItemKind.SONG }.map { it.toTrack() }

/** Replaces the queue with the songs among [items] and plays the one at [startIndex] (an index into [items]). */
fun playItems(items: List<Item>, startIndex: Int) = playSongs(items, startIndex, shuffled = null)

/** [playItems] that turns shuffle on or off for the new queue, for the Play and Shuffle buttons. */
fun playItems(items: List<Item>, startIndex: Int, shuffled: Boolean) = playSongs(items, startIndex, shuffled)

/** With [shuffled] null the new queue keeps the shuffle only when the setting asks for it. */
private fun playSongs(items: List<Item>, startIndex: Int, shuffled: Boolean?) {
    val songs = items.filter { it.kind == ItemKind.SONG }
    val start = songs.indexOf(items.getOrNull(startIndex)).coerceAtLeast(0)
    IosPlayerController.playQueue(ListQueue(items = songs.map { it.toMediaMetadata() }, startIndex = start), shuffled)
}

/** Plays a song tapped on its own and continues with its radio, as a tapped song does on Android. */
fun playSong(item: Item) {
    if (item.kind != ItemKind.SONG) return playItems(listOf(item), 0)
    val metadata = item.toMediaMetadata()
    IosPlayerController.playQueue(YouTubeQueue(WatchEndpoint(videoId = youTubeId(metadata.id)), metadata), null)
}

/** Start radio from a menu: the song already in the player, or the video it is in, keeps playing, and its radio replaces what follows. */
fun startRadio(item: Item) {
    if (IosPlayer.state.value.current?.let { item.id == it.id || item.id == it.streamId } == true) return IosPlayerController.startRadioSeamlessly()
    playSong(item)
}

fun playItemsNext(items: List<Item>) = IosPlayer.playNext(items.toTracks())

fun addItemsToQueue(items: List<Item>) = IosPlayer.addToQueue(items.toTracks())

/** A song as a track, for the views that show a track (the lyrics share card). */
fun trackOf(item: Item): PlayerTrack = item.toTrack()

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
        isVideo = track.isVideo,
        artists = track.metadata?.artists.orEmpty().mapNotNull { artist -> ArtistEntity.pageId(artist.id)?.let { ArtistRef(it, artist.name) } },
    )
