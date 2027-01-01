package com.metrolist.music.playback

import androidx.datastore.preferences.core.stringPreferencesKey
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.songInVideoId
import kotlinx.serialization.Serializable

// The songs inside one long video (a compilation, a concert), as its description or a comment times them.

/** What to do with a long video whose songs are known: "ASK", "SPLIT" it into them or "KEEP" it whole. iOS only. */
val LongVideosKey = stringPreferencesKey("longVideos")

@Serializable
data class TracklistEntry(val startSeconds: Int, val title: String)

private val NAME_SEPARATOR = Regex("\\s[-–—]\\s")

/**
 * The entries as tracks of their own inside [video], [videoSeconds] long. A line mostly reads "Artist - Title";
 * it is taken the other way round when the second names repeat more, as artists do. A line with one name is a title,
 * and its artist the video's channel.
 */
fun List<TracklistEntry>.toSongs(video: PlayerTrack, videoSeconds: Double): List<PlayerTrack> {
    val names = map { it.title.split(NAME_SEPARATOR, limit = 2).map(String::trim) }
    fun repeats(side: Int): Int = names.filter { it.size == 2 }.map { it[side].lowercase() }.let { it.size - it.distinct().size }
    val channel = video.metadata?.artists?.firstOrNull() ?: video.artist?.let { MediaMetadata.Artist(video.artistId, it) }
    val artistSide = if (repeats(1) > repeats(0)) 1 else 0
    return mapIndexed { index, entry ->
        val end = getOrNull(index + 1)?.startSeconds ?: videoSeconds.toInt()
        val parts = names[index].takeIf { it.size == 2 && it.none(String::isEmpty) }
        MediaMetadata(
            id = songInVideoId(video.id, entry.startSeconds),
            title = parts?.get(1 - artistSide) ?: entry.title,
            artists = listOfNotNull(parts?.get(artistSide)?.let { MediaMetadata.Artist(null, it) } ?: channel),
            duration = (end - entry.startSeconds).coerceAtLeast(1),
            thumbnailUrl = video.artworkUrl,
            album = MediaMetadata.Album(video.id, video.title),
            musicVideoType = video.metadata?.musicVideoType,
            explicit = video.isExplicit,
        ).toPlayerTrack()
    }
}

/** The video a song is in, as far as the song tells. */
internal fun PlayerTrack.videoOfSong(): PlayerTrack =
    MediaMetadata(
        id = streamId,
        title = metadata?.album?.title ?: album ?: title,
        artists = emptyList(),
        duration = -1,
        thumbnailUrl = artworkUrl,
        musicVideoType = metadata?.musicVideoType,
        explicit = isExplicit,
    ).toPlayerTrack()

/** Puts [songs] in the place of the track at [at], the video they are in; what plays goes on playing. */
internal fun PlayerState.withSplit(songs: List<PlayerTrack>, at: Int = index): PlayerState {
    val video = queue.getOrNull(at) ?: return this
    if (songs.isEmpty() || songs.any { it.streamId != video.id }) return this
    val unshuffledAt = unshuffledQueue.indexOf(video)
    val split =
        copy(
            queue = queue.take(at) + songs + queue.drop(at + 1),
            unshuffledQueue = if (unshuffledAt < 0) unshuffledQueue else unshuffledQueue.take(unshuffledAt) + songs + unshuffledQueue.drop(unshuffledAt + 1),
        )
    if (at != index) return split.copy(index = if (at < index) index + songs.size - 1 else index)
    // Before the first song the first is taken to play.
    val playing = songs.indexOfLast { it.startSeconds <= positionSeconds }.coerceAtLeast(0)
    return split.copy(
        index = index + playing,
        positionSeconds = (positionSeconds - songs[playing].startSeconds).coerceAtLeast(0.0),
        durationSeconds = songs[playing].durationSeconds,
    )
}

/** A queue with its songs inside videos put back together: each run of songs of one video is that video again. */
internal class JoinedQueue(tracks: List<PlayerTrack>, video: (PlayerTrack) -> PlayerTrack) {
    val queue: List<PlayerTrack>

    /** Where each entry of the original queue is in [queue]. */
    private val places: IntArray

    init {
        val joined = mutableListOf<PlayerTrack>()
        places = IntArray(tracks.size)
        tracks.forEachIndexed { index, track ->
            val goesOn = track.isInVideo && index > 0 && tracks[index - 1].let { it.isInVideo && it.streamId == track.streamId }
            if (!goesOn) joined += if (track.isInVideo) video(track) else track
            places[index] = joined.lastIndex
        }
        queue = joined
    }

    fun placeOf(index: Int): Int = places.getOrElse(index) { if (index < 0) index else queue.size }
}

/** The state as Connect and Listen Together know it, which play whole videos only; [joined] is made of its queue. */
internal fun PlayerState.whole(joined: JoinedQueue, joinedUnshuffled: JoinedQueue): PlayerState {
    val place = joined.placeOf(index)
    val inVideo = current?.isInVideo == true
    return copy(
        queue = joined.queue,
        unshuffledQueue = joinedUnshuffled.queue,
        index = place,
        positionSeconds = positionSeconds + (current?.startSeconds ?: 0),
        durationSeconds = if (inVideo) joined.queue.getOrNull(place)?.durationSeconds ?: 0.0 else durationSeconds,
    )
}

private val TIME = Regex("(?:(\\d{1,2}):)?(\\d{1,3}):([0-5]\\d)(?![\\d:])")
private val LINK = Regex("https?://\\S+")
private val EMPTY_BRACKETS = Regex("[(\\[【]\\s*[-–—~]?\\s*[)\\]】]")
private val NUMBER = Regex("^#?(\\d{1,3})(?:\\s*[.):\\-]\\s*|\\s+)(?=\\S)")
private const val EDGES = " \t\u00a0-–—|:：.,~•·►▶→*"
private const val MIN_SONGS = 3
private const val MAX_FIRST_START = 120

/**
 * The songs timed in [text], a description or a comment: the longest run of lines whose times go up. Null unless
 * it reads as a tracklist, with at least three songs from near the start, so that remarks on moments do not count.
 * [durationSeconds] 0 is unknown.
 */
fun parseTracklist(text: String, durationSeconds: Int): List<TracklistEntry>? {
    val runs = mutableListOf(mutableListOf<TracklistEntry>())
    for (entry in timedLines(text, durationSeconds)) {
        if (runs.last().lastOrNull()?.let { entry.startSeconds <= it.startSeconds } == true) runs += mutableListOf<TracklistEntry>()
        runs.last() += entry
    }
    return runs.filter { it.size >= MIN_SONGS && it.first().startSeconds <= MAX_FIRST_START }.maxByOrNull { it.size }?.withoutNumbers()
}

/** A tracklist the user wrote: every timed line, in the order of their times. */
fun parseWrittenTracklist(text: String, durationSeconds: Int): List<TracklistEntry> =
    timedLines(text, durationSeconds).sortedBy { it.startSeconds }.distinctBy { it.startSeconds }.withoutNumbers()

/** As [parseWrittenTracklist] reads it back. */
fun List<TracklistEntry>.toText(): String = joinToString("\n") { "${clock(it.startSeconds)} ${it.title}" }

private fun clock(seconds: Int): String {
    fun Int.two() = toString().padStart(2, '0')
    val hours = seconds / 3600
    val minutes = seconds / 60 % 60
    return if (hours > 0) "$hours:${minutes.two()}:${(seconds % 60).two()}" else "$minutes:${(seconds % 60).two()}"
}

private fun timedLines(text: String, durationSeconds: Int): List<TracklistEntry> {
    val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
    return lines.mapIndexedNotNull { index, line ->
        val time = TIME.find(line) ?: return@mapIndexedNotNull null
        val (hours, minutes, seconds) = time.destructured
        val start = (hours.toIntOrNull() ?: 0) * 3600 + minutes.toInt() * 60 + seconds.toInt()
        if (durationSeconds in 1..start) return@mapIndexedNotNull null
        // A line can also hold the song's end; a time alone is followed by the title on the next line.
        val title = titleOf(line).ifEmpty { lines.getOrNull(index + 1)?.takeIf { !TIME.containsMatchIn(it) }?.let(::titleOf).orEmpty() }
        if (title.isEmpty()) null else TracklistEntry(start, title)
    }
}

private fun titleOf(line: String): String =
    line.replace(LINK, " ").replace(TIME, " ").replace(EMPTY_BRACKETS, " ").replace(Regex("\\s+"), " ").trim { it in EDGES }

/** Without "1.", "2.", ... when the lines are numbered; "7 rings" on its own keeps its number. */
private fun List<TracklistEntry>.withoutNumbers(): List<TracklistEntry> {
    val numbers = map { NUMBER.find(it.title) }
    val first = numbers.firstOrNull()?.groupValues?.get(1)?.toInt()
    if (size < 2 || first == null || numbers.withIndex().any { (i, match) -> match?.groupValues?.get(1)?.toInt() != first + i }) return this
    return map { it.copy(title = it.title.replaceFirst(NUMBER, "").trim { char -> char in EDGES }) }
}
