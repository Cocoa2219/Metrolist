package com.metrolist.music.playback

import androidx.datastore.preferences.core.booleanPreferencesKey
import kotlinx.serialization.Serializable

// The songs inside one long video (a compilation, a concert), as its description or a comment times them.

/** Whether next and previous go from song to song inside a video that has a [Tracklist]. iOS only. */
val SkipWithinVideoKey = booleanPreferencesKey("skipWithinVideo")

@Serializable
data class TracklistEntry(val startSeconds: Int, val title: String)

data class Tracklist(
    val trackId: String,
    val entries: List<TracklistEntry>,
    /** Written by the user. */
    val isManual: Boolean = false,
) {
    /** The entry playing at [seconds]; -1 before the first. A seek can land a little before its target, which counts as there. */
    fun indexAt(seconds: Double): Int = entries.indexOfLast { it.startSeconds <= seconds + SEEK_SLACK }

    /** Where Next goes from [seconds]; null past the last song. */
    fun nextStart(seconds: Double): Int? = entries.getOrNull(indexAt(seconds) + 1)?.startSeconds

    /** Where Previous goes from [seconds]: the song's start, or the song before when it has only just begun; null before the first. */
    fun previousStart(seconds: Double): Int? {
        val index = indexAt(seconds)
        val current = entries.getOrNull(index) ?: return null
        return if (seconds - current.startSeconds > RESTART_AFTER) current.startSeconds else entries.getOrNull(index - 1)?.startSeconds
    }

    /** The entry at [index] as a track of its own, for its lyrics and versions; it cannot be played. */
    fun song(index: Int, video: PlayerTrack, videoSeconds: Double): PlayerTrack? {
        val entry = entries.getOrNull(index) ?: return null
        val end = entries.getOrNull(index + 1)?.startSeconds?.toDouble() ?: videoSeconds
        return PlayerTrack(
            id = "$trackId$SONG_MARK${entry.startSeconds}",
            title = entry.title,
            artist = video.artist,
            artworkUrl = video.artworkUrl,
            durationSeconds = (end - entry.startSeconds).coerceAtLeast(0.0),
        )
    }

    private companion object {
        const val SEEK_SLACK = 1.0
        const val RESTART_AFTER = 3.0
    }
}

// No YouTube id has a "#".
private const val SONG_MARK = '#'

/** The second a song inside a video starts at, from its id; null for any other track's id. */
fun songStartOf(id: String): Int? = if (SONG_MARK in id) id.substringAfterLast(SONG_MARK).toIntOrNull() else null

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
