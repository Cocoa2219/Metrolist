package com.metrolist.music.playback

import com.metrolist.music.db.entities.ArtistEntity
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.isSongInVideo
import kotlin.random.Random

// PlayerState as PlayerController presents it.

fun MediaMetadata.toPlayerTrack() =
    PlayerTrack(
        id = id,
        title = title,
        // A song whose tracklist names no artist shows the video it is in.
        artist = artists.joinToString { it.name }.ifEmpty { if (isSongInVideo(id)) album?.title else null },
        artworkUrl = thumbnailUrl,
        durationSeconds = duration.coerceAtLeast(0).toDouble(),
        artistId = ArtistEntity.pageId(artists.firstOrNull()?.id),
        album = album?.title,
        // A video has no album page.
        albumId = album?.id.takeUnless { isSongInVideo(id) },
        isExplicit = explicit,
        metadata = this,
    )

fun PlayerTrack.toMediaMetadata(): MediaMetadata =
    metadata ?: MediaMetadata(
        id = id,
        title = title,
        artists = listOfNotNull(artist?.let { MediaMetadata.Artist(artistId, it) }),
        duration = durationSeconds.toInt(),
        thumbnailUrl = artworkUrl,
        album = albumId?.let { MediaMetadata.Album(it, album.orEmpty()) },
        explicit = isExplicit,
    )

internal val PlayerState.playbackState: PlaybackState
    get() =
        when {
            isLoading -> PlaybackState.BUFFERING
            current == null || error != null -> PlaybackState.IDLE
            else -> PlaybackState.READY
        }

internal val PlayerState.playWhenReady: Boolean get() = isPlaying || isLoading

// PersistPlayerState stores the Media3 constants, so that the file means the same on every platform.

internal val RepeatMode.persisted: Int
    get() =
        when (this) {
            RepeatMode.OFF -> 0
            RepeatMode.ONE -> 1
            RepeatMode.ALL -> 2
        }

internal val PlaybackState.persisted: Int get() = ordinal + 1

/** The uid is the song id plus how many times that song came earlier in the queue, so it survives moves of other songs. */
internal fun List<PlayerTrack>.toQueueItems(): List<QueueItem> {
    val seen = mutableMapOf<String, Int>()
    return map { track ->
        val occurrence = seen.getOrElse(track.id) { 0 }
        seen[track.id] = occurrence + 1
        QueueItem(uid = "${track.id}#$occurrence", metadata = track.toMediaMetadata(), isUserQueued = false)
    }
}

/**
 * Applies [edit] to the queue in its unshuffled order. With shuffle on, what is still to come is
 * shuffled again afterwards.
 */
internal fun PlayerState.editUnshuffled(random: Random = Random, edit: (PlayerState) -> PlayerState): PlayerState =
    if (shuffle) edit(withShuffle(false)).withShuffle(true, random) else edit(this)

/** Inserts [tracks] before the entry at [at]; the current track stays current. */
internal fun PlayerState.withInserted(at: Int, tracks: List<PlayerTrack>): PlayerState {
    val position = at.coerceIn(0, queue.size)
    return copy(
        queue = queue.take(position) + tracks + queue.drop(position),
        index =
            when {
                queue.isEmpty() && tracks.isNotEmpty() -> 0
                index >= position -> index + tracks.size
                else -> index
            },
    )
}

/** Removes the entries from [from] (inclusive) to [to] (exclusive); see [withRemoved] for the current track. */
internal fun PlayerState.withRemovedRange(from: Int, to: Int): PlayerState =
    (to.coerceAtMost(queue.size) - 1 downTo from.coerceAtLeast(0)).fold(this) { state, at -> state.withRemoved(at) }

/** Swaps in fresh [metadata] for every queued entry of that song. */
internal fun PlayerState.withMetadataRefreshed(metadata: MediaMetadata): PlayerState {
    val track = metadata.toPlayerTrack()
    fun List<PlayerTrack>.refreshed() = map { if (it.id == metadata.id) track else it }
    return copy(queue = queue.refreshed(), unshuffledQueue = unshuffledQueue.refreshed(), autoplayQueue = autoplayQueue.refreshed())
}
