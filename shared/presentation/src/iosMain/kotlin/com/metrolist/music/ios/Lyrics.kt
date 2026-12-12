package com.metrolist.music.ios

import co.touchlab.kermit.Logger
import com.metrolist.music.db.entities.LyricsEntity
import com.metrolist.music.lyrics.LyricsEntry
import com.metrolist.music.playback.IosPlayerController
import com.metrolist.music.viewmodels.parseLyricsEntries
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

/**
 * The lyrics of a track as the Now Playing panel shows them: still [isLoading], none (no [lines]),
 * or lines that are time-synced or, when not [isSynced], plain text with `startSeconds` -1.
 *
 * ponytail: one flat class instead of a sealed Loading / None / Lines, which Swift reads without a switch.
 */
data class LyricsState(
    val isLoading: Boolean,
    val lines: List<LyricLine> = emptyList(),
    val isSynced: Boolean = false,
    val provider: String = "",
)

/**
 * The stored lyrics of [trackId], kept up to date. A track without a stored answer is looked up with
 * the providers while this is collected, as MusicService does while lyrics are shown; that needs the
 * track to be the current one, since the search goes by its title, artists and duration.
 */
fun lyrics(trackId: String): Flow<LyricsState> =
    if (sampleMode) {
        flow {
            emit(LyricsState(isLoading = true))
            emit(LyricsState(isLoading = false, lines = sample { lyrics(trackId) }, isSynced = true))
        }
    } else {
        flow {
            val database = SharedDependencies.database
            database.lyrics(trackId).distinctUntilChanged().collect { stored ->
                if (stored != null) {
                    emit(withContext(Dispatchers.Default) { stored.toState() })
                    return@collect
                }
                emit(LyricsState(isLoading = true))
                val metadata = IosPlayerController.mediaMetadata.value?.takeIf { it.id == trackId }
                if (metadata == null) {
                    emit(LyricsState(isLoading = false))
                } else {
                    // The stored answer, also "not found", comes back through the database flow.
                    val found = SharedDependencies.lyricsHelper.getLyrics(metadata)
                    database.upsert(LyricsEntity(trackId, found.lyrics, found.provider))
                }
            }
        }.catch { e ->
            Logger.w("Could not load the lyrics of $trackId", e, "Lyrics")
            emit(LyricsState(isLoading = false))
        }
    }

/** Forgets the stored lyrics of [trackId]; a [lyrics] flow that is being collected then searches again. */
@Throws(Throwable::class)
suspend fun refetchLyrics(trackId: String) {
    val database = SharedDependencies.database
    database.lyrics(trackId).first()?.let { database.delete(it) }
}

private fun LyricsEntity.toState(): LyricsState {
    val entries = parseLyricsEntries(lyrics)
    val isSynced = entries.firstOrNull() === LyricsEntry.HEAD_LYRICS_ENTRY
    val lines = if (isSynced) entries.toSyncedLines() else entries.filter { it.text.isNotBlank() }.map { LyricLine(-1.0, it.text) }
    return LyricsState(isLoading = false, lines = lines, isSynced = isSynced, provider = provider)
}

/**
 * Android's AccompanistLyrics.toSyncedLyrics: the ends are found before blank lines are dropped, and
 * background vocals with words go under the last line with words, unless a line without words came
 * between; without such a line they are ordinary lines.
 */
internal fun List<LyricsEntry>.toSyncedLines(): List<LyricLine> {
    val lines = mutableListOf<LyricLine>()
    var lastMain = -1
    forEachIndexed { index, entry ->
        if (entry.text.isBlank()) return@forEachIndexed
        val start = entry.time
        val end =
            (entry.words?.lastOrNull()?.let { (it.endTime * 1000).toLong() }
                ?: subList(index + 1, size).firstOrNull { !it.isBackground }?.time
                ?: (start + LAST_LINE_MS)).coerceAtLeast(start)
        val words = entry.timedWords()
        val line = LyricLine(start / 1000.0, entry.text, words, end / 1000.0, entry.agent == "v2")
        val main = lines.getOrNull(lastMain)
        if (entry.isBackground && words.isNotEmpty() && main != null) {
            lines[lastMain] = main.copy(background = main.background + line.copy(isEnd = main.isEnd))
        } else if (words.isNotEmpty()) {
            lines += line
            lastMain = lines.lastIndex
        } else {
            lines += line
            if (!entry.isBackground) lastMain = -1
        }
    }
    return lines
}

private const val LAST_LINE_MS = 5000L

private fun LyricsEntry.timedWords(): List<LyricWord> {
    val words = words.orEmpty()
    return words.map { word ->
        val text = if (word.hasTrailingSpace) "${word.text} " else word.text
        LyricWord(text, word.startTime, word.endTime.coerceAtLeast(word.startTime))
    }
}
