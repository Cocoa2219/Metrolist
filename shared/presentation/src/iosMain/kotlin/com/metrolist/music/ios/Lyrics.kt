package com.metrolist.music.ios

import co.touchlab.kermit.Logger
import com.metrolist.music.betterlyrics.TTMLParser
import com.metrolist.music.core.ioDispatcher
import com.metrolist.music.db.entities.LyricsEntity
import com.metrolist.music.lyrics.LrcRedLyricsProvider
import com.metrolist.music.lyrics.LyricsEntry
import com.metrolist.music.lyrics.LyricsQuality
import com.metrolist.music.lyrics.LyricsUtils
import com.metrolist.music.lyrics.isTtml
import com.metrolist.music.lyrics.lyricsQuality
import com.metrolist.music.lyrics.lyricsTextLooksSynced
import com.metrolist.music.lyrics.normalizeIsrc
import com.metrolist.music.playback.IosPlayerController
import com.metrolist.music.viewmodels.parseLyricsEntries
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.withContext

/** [OFFLINE]: nothing is stored and the search waits for the network. [FAILED]: the search threw. */
enum class LyricsStatus { LOADING, FOUND, NOT_FOUND, OFFLINE, FAILED }

/**
 * The lyrics of a track as the Now Playing panel shows them: still [isLoading], none (no [lines]),
 * or lines that are time-synced or, when not [isSynced], plain text with `startSeconds` -1.
 * Synced times already include the song's [offsetMs], Android's lyricsOffset: positive shows the lyrics earlier.
 *
 * ponytail: one flat class instead of a sealed Loading / None / Lines, which Swift reads without a switch.
 */
data class LyricsState(
    val isLoading: Boolean,
    val lines: List<LyricLine> = emptyList(),
    val isSynced: Boolean = false,
    val provider: String = "",
    val status: LyricsStatus = when {
        isLoading -> LyricsStatus.LOADING
        lines.isEmpty() -> LyricsStatus.NOT_FOUND
        else -> LyricsStatus.FOUND
    },
    val offsetMs: Int = 0,
)

/**
 * The stored lyrics of [trackId], kept up to date. A track without a stored answer is looked up with
 * the providers while this is collected, as MusicService does while lyrics are shown; that needs the
 * track to be the current one, since the search goes by its title, artists and duration.
 */
fun lyrics(trackId: String): Flow<LyricsState> =
    combine(
        // Romanized before the offset, so a timing step does not romanize the song again.
        combine(storedLyrics(trackId), romanizeOptions()) { state, options ->
            try {
                withContext(Dispatchers.Default) { state.romanized(options) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w("Could not romanize the lyrics of $trackId", e, "Lyrics")
                state
            }
        },
        lyricsOffset(trackId),
    ) { state, offset -> state.shifted(offset) }

private fun storedLyrics(trackId: String): Flow<LyricsState> =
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
                val metadata = IosPlayerController.mediaMetadata.value?.takeIf { it.id == trackId }
                if (metadata == null) {
                    emit(LyricsState(isLoading = false))
                    return@collect
                }
                // Offline the helper answers "not found", which must not be stored as the song's answer.
                val network = SharedDependencies.networkConnectivity
                if (!network.isCurrentlyConnected()) {
                    emit(LyricsState(isLoading = false, status = LyricsStatus.OFFLINE))
                    network.networkStatus.first { it }
                }
                emit(LyricsState(isLoading = true))
                val found =
                    try {
                        SharedDependencies.lyricsHelper.getLyrics(metadata)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logger.w("Could not search the lyrics of $trackId", e, "Lyrics")
                        emit(LyricsState(isLoading = false, status = LyricsStatus.FAILED))
                        return@collect
                    }
                // The stored answer, also "not found", comes back through the database flow.
                database.upsert(LyricsEntity(trackId, found.lyrics, found.provider))
            }
        }.catch { e ->
            Logger.w("Could not load the lyrics of $trackId", e, "Lyrics")
            emit(LyricsState(isLoading = false, status = LyricsStatus.FAILED))
        }
    }

/** Forgets the stored lyrics of [trackId]; a [lyrics] flow that is being collected then searches again. */
@Throws(Throwable::class)
suspend fun refetchLyrics(trackId: String) {
    val database = SharedDependencies.database
    database.lyrics(trackId).first()?.let { database.delete(it) }
}

private data class RomanizeOptions(val languages: List<String>, val byLine: Boolean)

private fun romanizeOptions(): Flow<RomanizeOptions> =
    settingsSnapshots()
        .map { RomanizeOptions(it.romanizedLanguages(), it.isOn(BoolSetting.LYRICS_ROMANIZE_CYRILLIC_BY_LINE)) }
        .distinctUntilChanged()

/**
 * Android's romanization for the lines whose source gave none, in the enabled languages iOS can
 * romanize; the language is told from the whole song unless [RomanizeOptions.byLine].
 */
private suspend fun LyricsState.romanized(options: RomanizeOptions): LyricsState {
    if (options.languages.isEmpty() || lines.isEmpty()) return this
    val song = lines.joinToString("\n") { it.text }
    suspend fun LyricLine.romanized(): LyricLine =
        copy(
            romanization = romanization
                ?: LyricsUtils.romanize(song, text, options.languages, options.byLine)?.takeIf { it.isNotBlank() && it.trim() != text.trim() },
            background = background.map { it.romanized() },
        )
    return copy(lines = lines.map { it.romanized() })
}

private const val MAX_LYRICS_OFFSET_MS = 15_000

private fun lyricsOffset(trackId: String): Flow<Int> =
    if (sampleMode) {
        flow { emit(0) }
    } else {
        SharedDependencies.database.song(trackId)
            .map { it?.song?.lyricsOffset ?: 0 }
            .distinctUntilChanged()
            .catch { emit(0) }
    }

/** Stores the song's lyrics offset, as Android's lyrics menu does; the song is added first when it has no row yet. */
@Throws(Throwable::class)
suspend fun setLyricsOffset(trackId: String, offsetMs: Int) {
    if (sampleMode) return
    val database = SharedDependencies.database
    if (database.songEntity(trackId) == null) {
        IosPlayerController.mediaMetadata.value?.takeIf { it.id == trackId }?.let { database.insert(it) }
    }
    database.updateLyricsOffset(trackId, offsetMs.coerceIn(-MAX_LYRICS_OFFSET_MS, MAX_LYRICS_OFFSET_MS))
}

private fun LyricsState.shifted(offsetMs: Int): LyricsState =
    if (!isSynced || offsetMs == 0) copy(offsetMs = offsetMs) else copy(lines = lines.map { it.shifted(offsetMs / 1000.0) }, offsetMs = offsetMs)

private fun LyricLine.shifted(seconds: Double): LyricLine =
    copy(
        startSeconds = (startSeconds - seconds).coerceAtLeast(0.0),
        endSeconds = (endSeconds - seconds).coerceAtLeast(0.0),
        words = words.map { it.copy(startSeconds = (it.startSeconds - seconds).coerceAtLeast(0.0), endSeconds = (it.endSeconds - seconds).coerceAtLeast(0.0)) },
        background = background.map { it.shifted(seconds) },
    )

/** Android's search result labels: word by word, line by line, or plain text. */
enum class LyricsSync { WORD, LINE, PLAIN }

/** [preview] is the text without times, for the result list. */
data class LyricsSearchResult(val provider: String, val lyrics: String, val preview: String, val sync: LyricsSync)

data class LyricsSearchState(val results: List<LyricsSearchResult>, val isLoading: Boolean)

/** Whether [isrc] reads as an ISRC once spaces and dashes are dropped. */
fun isValidIsrc(isrc: String): Boolean = normalizeIsrc(isrc) != null

/**
 * Android's lyrics search: an [isrc] names the exact recording on lrc.red, whose lyrics come first, then
 * every enabled provider's results as they arrive. The last state is not [LyricsSearchState.isLoading].
 */
fun searchLyrics(trackId: String, title: String, artist: String, isrc: String): Flow<LyricsSearchState> =
    channelFlow {
        val results = MutableStateFlow(emptyList<LyricsSearchResult>())
        // Providers answer on their own threads.
        fun add(provider: String, lyrics: String) {
            val result = LyricsSearchResult(provider, lyrics, lyricsPreview(lyrics), lyricsSync(lyrics))
            trySend(LyricsSearchState(results.updateAndGet { it + result }, isLoading = true))
        }
        send(LyricsSearchState(emptyList(), isLoading = true))
        withContext(ioDispatcher) {
            normalizeIsrc(isrc)?.let { code ->
                LrcRedLyricsProvider.getLyricsByIsrc(code).onSuccess { add(LrcRedLyricsProvider.name, it) }
            }
            val metadata = IosPlayerController.mediaMetadata.value?.takeIf { it.id == trackId }
            SharedDependencies.lyricsHelper.getAllLyrics(trackId, title, artist, metadata?.duration ?: -1, metadata?.album?.title) {
                add(it.providerName, it.lyrics)
            }
        }
        send(LyricsSearchState(results.value, isLoading = false))
    }.conflate()

private fun lyricsPreview(lyrics: String): String =
    if (isTtml(lyrics) || lyricsTextLooksSynced(lyrics)) LyricsUtils.parseLyrics(lyrics).joinToString("\n") { it.text } else lyrics

private fun lyricsSync(lyrics: String): LyricsSync =
    when (lyricsQuality(lyrics)) {
        LyricsQuality.WORD_SYNCED -> LyricsSync.WORD
        LyricsQuality.LINE_SYNCED -> LyricsSync.LINE
        else -> LyricsSync.PLAIN
    }

/** The stored lyrics as Android's editor shows them: TTML as LRC, nothing for "not found". */
@Throws(Throwable::class)
suspend fun editableLyrics(trackId: String): String {
    val stored = SharedDependencies.database.lyrics(trackId).first()?.lyrics
    if (stored == null || stored == LyricsEntity.LYRICS_NOT_FOUND) return ""
    return withContext(Dispatchers.Default) { if (isTtml(stored)) TTMLParser.toLRC(TTMLParser.parseTTML(stored)) else stored }
}

/** Stores [lyrics] as the song's: a search result under its [provider], an edit (null) under the stored one or "Manual". */
@Throws(Throwable::class)
suspend fun saveLyrics(trackId: String, lyrics: String, provider: String?) {
    val database = SharedDependencies.database
    val kept = provider ?: database.lyrics(trackId).first()?.provider?.takeIf { it.isNotBlank() } ?: "Manual"
    database.upsert(LyricsEntity(trackId, lyrics, kept))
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
        val line =
            LyricLine(
                start / 1000.0,
                entry.text,
                words,
                end / 1000.0,
                entry.agent == "v2",
                translation = entry.sourceTranslation?.takeIf { it.isNotBlank() },
                romanization = entry.romanization(),
            )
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

/** The source's line romanization, else its words' own, joined; none that only repeats the line. */
private fun LyricsEntry.romanization(): String? =
    (sourceRomanization?.takeIf { it.isNotBlank() }
        ?: words.orEmpty().mapNotNull { it.phonetic?.takeIf(String::isNotBlank) }.joinToString(" ").takeIf { it.isNotBlank() })
        ?.takeIf { it.trim() != text.trim() }

private fun LyricsEntry.timedWords(): List<LyricWord> {
    val words = words.orEmpty()
    return words.map { word ->
        val text = if (word.hasTrailingSpace) "${word.text} " else word.text
        LyricWord(text, word.startTime, word.endTime.coerceAtLeast(word.startTime))
    }
}
