package com.metrolist.music.playback

// The queue as the app lists it: each run of songs of one video hangs under a row for the video.

/**
 * A row of the queue: a track, or with [isVideo] the video over the [count] songs from [index] on, where [track]
 * is the video. [index] counts the tracks, not the rows. [isFirst] and [isLast] are of a song among those under its video.
 */
data class QueueTreeRow(
    val id: String,
    val track: PlayerTrack,
    val index: Int,
    val count: Int,
    val isVideo: Boolean,
    val isFolded: Boolean = false,
    val isFirst: Boolean = false,
    val isLast: Boolean = false,
)

/** Moves [count] tracks from [index] on so that they stand before the track now at [to]. */
data class QueueMove(val index: Int, val count: Int, val to: Int)

internal fun queueTree(tracks: List<PlayerTrack>, folded: Set<String>, videoOf: (PlayerTrack) -> PlayerTrack): List<QueueTreeRow> {
    val rows = mutableListOf<QueueTreeRow>()
    val seen = mutableMapOf<String, Int>()
    // A queue may hold a track more than once, and a video's songs in several places.
    fun idOf(key: String): String = "$key#${seen.getOrElse(key) { 0 }.also { seen[key] = it + 1 }}"
    var index = 0
    while (index < tracks.size) {
        val track = tracks[index]
        if (!track.isInVideo) {
            rows += QueueTreeRow(idOf(track.id), track, index, 1, isVideo = false)
            index++
            continue
        }
        var end = index + 1
        while (end < tracks.size && tracks[end].let { it.isInVideo && it.streamId == track.streamId }) end++
        val id = idOf("video:${track.streamId}")
        val isFolded = id in folded
        rows += QueueTreeRow(id, videoOf(track), index, end - index, isVideo = true, isFolded = isFolded)
        for (at in index until end) {
            // Counted also while folded, so that a song keeps its id.
            val songId = idOf(tracks[at].id)
            if (!isFolded) rows += QueueTreeRow(songId, tracks[at], at, 1, isVideo = false, isFirst = at == index, isLast = at == end - 1)
        }
        index = end
    }
    return rows
}

/** What dropping the row at [from] before the row at [to] does to the tracks; null when nothing moves. A video takes its songs along. */
fun moveInTree(rows: List<QueueTreeRow>, from: Int, to: Int): QueueMove? {
    val row = rows.getOrNull(from) ?: return null
    val target = rows.getOrNull(to)?.index ?: rows.last().let { it.index + it.count }
    return QueueMove(row.index, row.count, target).takeUnless { target in row.index..row.index + row.count }
}

fun movedTracks(tracks: List<PlayerTrack>, move: QueueMove): List<PlayerTrack> = tracks.moved(move)

private fun <T> List<T>.moved(move: QueueMove): List<T> {
    val block = subList(move.index, move.index + move.count)
    val before = subList(0, move.to).filterIndexed { i, _ -> i !in move.index until move.index + move.count }
    val after = subList(move.to, size).filterIndexed { i, _ -> i + move.to !in move.index until move.index + move.count }
    return before + block + after
}

/** The current track stays current. */
internal fun PlayerState.withMoved(move: QueueMove): PlayerState {
    if (move.count <= 0 || move.index < 0 || move.index + move.count > queue.size || move.to !in 0..queue.size) return this
    return copy(queue = queue.moved(move), index = queue.indices.toList().moved(move).indexOf(index))
}
