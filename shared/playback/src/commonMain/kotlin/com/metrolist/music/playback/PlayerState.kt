package com.metrolist.music.playback

import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.isSongInVideo
import com.metrolist.music.models.songStartOf
import com.metrolist.music.models.youTubeId
import kotlin.random.Random

data class PlayerTrack(
    val id: String,
    val title: String,
    val artist: String?,
    val artworkUrl: String?,
    val durationSeconds: Double = 0.0,
    val artistId: String? = null,
    val album: String? = null,
    val albumId: String? = null,
    val isExplicit: Boolean = false,
    /** What the track was queued from, when that was a [MediaMetadata]; the other fields are its display form. */
    val metadata: MediaMetadata? = null,
) {
    val isVideo: Boolean get() = metadata?.isVideoSong == true

    /** True when the artwork is a 16:9 video frame; other video-typed tracks (uploads) carry a square cover. */
    val hasVideoFrame: Boolean get() = isVideo && hasFrameArtwork

    /** Whether this is a part of a long video, which the player plays as a song of its own. */
    val isInVideo: Boolean get() = isSongInVideo(id)

    /** The second of the stream this track starts at; 0 unless [isInVideo]. */
    val startSeconds: Int get() = songStartOf(id) ?: 0

    /** What YouTube, the cache and the downloads know the stream by. */
    val streamId: String get() = youTubeId(id)

    internal val hasFrameArtwork: Boolean get() = artworkUrl?.contains("ytimg.com/vi") == true
}

enum class RepeatMode { OFF, ALL, ONE }

data class PlayerState(
    val queue: List<PlayerTrack> = emptyList(),
    val index: Int = -1,
    val isPlaying: Boolean = false,
    val isLoading: Boolean = false,
    val positionSeconds: Double = 0.0,
    val durationSeconds: Double = 0.0,
    val error: String? = null,
    val shuffle: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val autoplay: Boolean = true,
    /** Tracks that continue playback after the queue ends while [autoplay] is on. */
    val autoplayQueue: List<PlayerTrack> = emptyList(),
    /** The queue order from before shuffle was turned on. */
    val unshuffledQueue: List<PlayerTrack> = emptyList(),
    /**
     * Whether a song is a music video, by id, as its library row or its resolved stream says. Many
     * sources queue a track without its video type, so this outranks what the track carries.
     */
    val knownVideo: Map<String, Boolean> = emptyMap(),
) {
    val current: PlayerTrack? get() = queue.getOrNull(index)
    val history: List<PlayerTrack> get() = queue.take(index.coerceAtLeast(0))
    val upcoming: List<PlayerTrack> get() = queue.drop(index + 1)

    /** [PlayerTrack.hasVideoFrame] of the current track, with [knownVideo] applied. */
    val currentHasVideoFrame: Boolean
        get() = current?.let { it.hasFrameArtwork && (knownVideo[it.streamId] ?: it.isVideo) } == true
}

internal fun PlayerState.withPlayNext(tracks: List<PlayerTrack>): PlayerState =
    copy(queue = queue.take(index + 1) + tracks + queue.drop(index + 1))

internal fun PlayerState.withAdded(tracks: List<PlayerTrack>): PlayerState = copy(queue = queue + tracks)

/** Moves the track at [from] so that it ends up at [to]; the current track stays current. */
internal fun PlayerState.withMoved(from: Int, to: Int): PlayerState {
    if (from !in queue.indices || to !in queue.indices || from == to) return this
    val moved = queue.toMutableList().apply { add(to, removeAt(from)) }
    val newIndex =
        when {
            index == from -> to
            index in (from + 1)..to -> index - 1
            index in to..<from -> index + 1
            else -> index
        }
    return copy(queue = moved, index = newIndex)
}

/** Removing the current track leaves [PlayerState.index] on its successor (or the new last track). */
internal fun PlayerState.withRemoved(at: Int): PlayerState {
    if (at !in queue.indices) return this
    val remaining = queue.filterIndexed { i, _ -> i != at }
    val newIndex = (if (at < index) index - 1 else index).coerceAtMost(remaining.lastIndex)
    return copy(queue = remaining, index = newIndex)
}

/** Puts [track] back at [at], undoing a [withRemoved]; the current track stays current. */
internal fun PlayerState.withInserted(at: Int, track: PlayerTrack): PlayerState {
    val position = at.coerceIn(0, queue.size)
    val inserted = queue.toMutableList().apply { add(position, track) }
    return copy(queue = inserted, index = if (position <= index) index + 1 else index)
}

internal fun PlayerState.withUpcomingCleared(): PlayerState = copy(queue = queue.take(index + 1))

/** What follows the current track becomes its radio, [tracks]; the songs still to come of the video it is in stay before it. */
internal fun PlayerState.withRadio(tracks: List<PlayerTrack>): PlayerState {
    val video = current?.takeIf { it.isInVideo }?.streamId
    return copy(queue = queue.filterIndexed { i, track -> i <= index || (track.isInVideo && track.streamId == video) } + tracks)
}

internal fun PlayerState.withAutoplayAppended(): PlayerState =
    copy(queue = queue + autoplayQueue, autoplayQueue = emptyList())

/**
 * The index to play after the current track, or null when playback stops.
 * Repeat-one only holds the track when it ends by itself; a skip moves on.
 */
internal fun PlayerState.nextIndex(userInitiated: Boolean): Int? =
    when {
        queue.isEmpty() -> null
        !userInitiated && repeatMode == RepeatMode.ONE -> index
        index + 1 < queue.size -> index + 1
        repeatMode != RepeatMode.OFF -> 0
        else -> null
    }

/** Turning shuffle on shuffles what is still to come; turning it off restores the original order. */
internal fun PlayerState.withShuffle(enabled: Boolean, random: Random = Random): PlayerState {
    if (enabled == shuffle) return this
    if (enabled) {
        return copy(
            shuffle = true,
            unshuffledQueue = queue,
            queue = queue.take(index + 1) + queue.drop(index + 1).shuffled(random),
        )
    }
    // Tracks added while shuffled are not in the original order; they keep their place at the end.
    val remaining = queue.withIndex().toMutableList()
    val restored = mutableListOf<IndexedValue<PlayerTrack>>()
    for (track in unshuffledQueue) {
        val position = remaining.indexOfFirst { it.value == track }
        if (position >= 0) restored += remaining.removeAt(position)
    }
    restored += remaining
    return copy(
        shuffle = false,
        unshuffledQueue = emptyList(),
        queue = restored.map { it.value },
        index = restored.indexOfFirst { it.index == index },
    )
}
