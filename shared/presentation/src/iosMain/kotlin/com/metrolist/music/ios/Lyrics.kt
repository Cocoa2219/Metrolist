package com.metrolist.music.ios

import co.touchlab.kermit.Logger
import com.metrolist.music.betterlyrics.TTMLParser
import com.metrolist.music.core.ioDispatcher
import com.metrolist.music.db.entities.LyricsEntity
import com.metrolist.music.lyrics.LrcRedLyricsProvider
import com.metrolist.music.lyrics.LyricsEntry
import com.metrolist.music.lyrics.LyricsPhonetics
import com.metrolist.music.lyrics.LyricsQuality
import com.metrolist.music.lyrics.LyricsUtils
import com.metrolist.music.lyrics.StoredTranslations
import com.metrolist.music.lyrics.storedTranslations
import com.metrolist.music.lyrics.isTtml
import com.metrolist.music.lyrics.lyricsQuality
import com.metrolist.music.lyrics.lyricsTextLooksSynced
import com.metrolist.music.lyrics.normalizeIsrc
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.IosPlayer
import com.metrolist.music.playback.songStartOf
import com.metrolist.music.playback.toMediaMetadata
import com.metrolist.music.viewmodels.parseLyricsEntries
import com.mocharealm.accompanist.lyrics.core.model.SyncedLyrics
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeAlignment
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeLine
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeSyllable
import com.mocharealm.accompanist.lyrics.core.utils.withPhonetics
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.Foundation.NSMakeRange
import platform.Foundation.NSString
import platform.Foundation.NSStringEnumerationByWords
import platform.Foundation.create
import platform.Foundation.enumerateSubstringsInRange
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
        // Romanized before the offset, so a timing step does not romanize the song again; nor does a
        // translation arriving or being turned off, which is put back on the lines afterwards.
        flow {
            var romanizedFrom: Pair<LyricsState, RomanizeOptions>? = null
            var romanized: LyricsState? = null
            combine(storedLyrics(trackId), romanizeOptions()) { state, options -> state to options }.collect { (state, options) ->
                val bare = state.withoutTranslations()
                if (romanizedFrom != bare to options) {
                    romanized =
                        try {
                            withContext(Dispatchers.Default) { bare.romanized(options).captioned() }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Logger.w("Could not romanize the lyrics of $trackId", e, "Lyrics")
                            bare
                        }
                    romanizedFrom = bare to options
                }
                emit(romanized!!.withTranslationsOf(state))
            }
        },
        lyricsOffset(trackId),
    ) { state, offset ->
        // A song inside a video has the times of the song; the panel goes by the video's.
        val start = songStartOf(trackId) ?: 0
        state.shifted(offset - start * 1000).copy(offsetMs = offset)
    }

private fun LyricLine.withoutTranslation(): LyricLine =
    copy(translation = null, background = background.map { it.copy(translation = null) })

private fun LyricsState.withoutTranslations(): LyricsState = copy(lines = lines.map { it.withoutTranslation() })

/** [source]'s translations on these lines, which were made from the same lines without them. */
private fun LyricsState.withTranslationsOf(source: LyricsState): LyricsState =
    copy(
        lines = lines.mapIndexed { index, line ->
            val from = source.lines.getOrNull(index)?.takeIf { it.text == line.text } ?: return@mapIndexed line
            line.copy(
                translation = from.translation,
                background = line.background.mapIndexed { b, vocal -> vocal.copy(translation = from.background.getOrNull(b)?.translation) },
            )
        },
    )

/** The shown track, or the song inside it, when it is [trackId]: on this device, or on the Connect device the app plays on. */
private fun shownMetadata(trackId: String): MediaMetadata? =
    (if (songStartOf(trackId) != null) songInVideo(trackId) else IosPlayer.state.value.current?.takeIf { it.id == trackId })?.toMediaMetadata()

private fun storedLyrics(trackId: String): Flow<LyricsState> =
    flow {
        val database = SharedDependencies.database
        database.lyrics(trackId).distinctUntilChanged().collect { stored ->
            if (stored != null) {
                emit(withContext(Dispatchers.Default) { stored.toState() })
                return@collect
            }
            val metadata = shownMetadata(trackId)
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
                    // A cover has the original's lyrics.
                    val original = originalOf(metadata)
                    if (original == null) {
                        val named = metadata.withSongNames()
                        val first = SharedDependencies.lyricsHelper.getLyrics(named)
                        // "Title - Artist" is as common in tracklists as "Artist - Title".
                        if (first.lyrics == LyricsEntity.LYRICS_NOT_FOUND && named.title != metadata.title) {
                            SharedDependencies.lyricsHelper.getLyrics(named.withNamesSwapped())
                        } else {
                            first
                        }
                    } else {
                        SharedDependencies.lyricsHelper.getLyrics(metadata.withSongOf(original)).fittedTo(metadata, original)
                    }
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

/** Forgets the stored lyrics of [trackId]; a [lyrics] flow that is being collected then searches again. */
@Throws(Throwable::class)
suspend fun refetchLyrics(trackId: String) {
    val database = SharedDependencies.database
    database.lyrics(trackId).first()?.let { database.delete(it) }
}

private data class RomanizeOptions(val languages: List<String>, val byLine: Boolean)

private fun romanizeOptions(): Flow<RomanizeOptions> =
    settingsSnapshots()
        .map {
            RomanizeOptions(it.romanizedLanguages(), it.isOn(BoolSetting.LYRICS_ROMANIZE_CYRILLIC_BY_LINE))
        }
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

/**
 * Android's Accompanist captions: a romanized Japanese, Chinese or Korean line is captioned word by
 * word by the phonetics engine instead of as a whole, long timed pieces split into words that read on
 * their own; other romanized lines keep the source's word romanization. Japanese songs get furigana,
 * always: the lyrics show or hide it themselves, so that turning it on or off animates.
 */
private fun LyricsState.captioned(): LyricsState {
    if (!isSynced || lines.isEmpty()) return this
    val japaneseSong = lines.any { line -> line.text.any(::isKana) }
    fun LyricLine.captioned(): LyricLine {
        val tag = romanization?.let { phoneticLanguageTag(text, japaneseSong) }
        val captionedWords = if (tag != null && words.isNotEmpty()) engineCaptions(tag) else words
        val rubyText = if (captionedWords.isEmpty()) text else captionedWords.joinToString("") { it.text }
        val ruby =
            if (japaneseSong) {
                LyricsPhonetics.furigana(rubyText).map { LyricRuby(it.start, it.end, it.reading) }
            } else {
                emptyList()
            }
        return copy(words = captionedWords, furigana = ruby, background = background.map { it.captioned() })
    }
    return copy(lines = lines.map { it.captioned() })
}

/** Android's toSyncedLyrics for one line, with its captions from [LyricsPhonetics]. */
private fun LyricLine.engineCaptions(languageTag: String): List<LyricWord> {
    val splits = words.map { word -> LyricsPhonetics.wordRanges(word.text.trimEnd(), languageTag) }
    // A source caption covers a whole phrase; only a line none of whose phrases splits keeps them.
    if (splits.all { it == null } && words.any { it.phonetic != null }) return words
    val syllables = words.withIndex().flatMap { (index, word) ->
        val start = (word.startSeconds * 1000).toInt()
        val end = (word.endSeconds * 1000).toInt().coerceAtLeast(start)
        val core = word.text.trimEnd()
        val parts = splits[index]
        if (parts == null) {
            listOf(KaraokeSyllable(content = word.text, start = start, end = end))
        } else {
            splitTimedWord(core, parts, start, end, core.length < word.text.length)
        }
    }
    val start = (startSeconds * 1000).toInt()
    val line = KaraokeLine.MainKaraokeLine(
        syllables, null, KaraokeAlignment.Unspecified, start, (endSeconds * 1000).toInt().coerceAtLeast(start), null,
        languageTag = languageTag,
    )
    val captioned = (SyncedLyrics(listOf(line)).withPhonetics(LyricsPhonetics).lines.firstOrNull() as? KaraokeLine)?.syllables ?: syllables
    return captionGroups(captioned, languageTag).flatMap { group ->
        // Accompanist's LyricsProfile.joinedPhonetic: a group's captions as one, on its first syllable.
        val caption = buildString {
            for (syllable in group) {
                val text = syllable.phonetic ?: continue
                if (isNotEmpty() && text.isNotEmpty()) append(syllable.phoneticSeparatorBefore)
                append(text)
            }
        }.ifBlank { null }
        group.mapIndexed { i, it -> LyricWord(it.content, it.start / 1000.0, it.end / 1000.0, caption.takeIf { i == 0 }) }
    }
}

/**
 * Accompanist's caption groups: Chinese and Japanese by dictionary word (CjkProfile, ICU's word breaks
 * on Android, the system's here), others up to a space (LyricsProfile).
 */
@OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)
private fun captionGroups(syllables: List<KaraokeSyllable>, languageTag: String): List<List<KaraokeSyllable>> {
    val text = syllables.joinToString("") { it.content }
    val words = mutableSetOf(0)
    if (languageTag != LyricsPhonetics.KOREAN) {
        val string = NSString.create(string = text)
        string.enumerateSubstringsInRange(NSMakeRange(0u, string.length), NSStringEnumerationByWords) { _, range, _, _ ->
            range.useContents { words += location.toInt(); words += (location + length).toInt() }
        }
    }
    val groups = mutableListOf<MutableList<KaraokeSyllable>>()
    var offset = 0
    for (syllable in syllables) {
        val spaced = groups.lastOrNull()?.last()?.content?.lastOrNull()?.isWhitespace() == true
        if (groups.isEmpty() || spaced || (languageTag != LyricsPhonetics.KOREAN && offset in words)) groups += mutableListOf<KaraokeSyllable>()
        groups.last() += syllable
        offset += syllable.content.length
    }
    return groups
}

/** Times each part of a word by its share of the word's characters; the word's own start and end are kept. */
private fun splitTimedWord(text: String, parts: List<IntRange>, start: Int, end: Int, trailingSpace: Boolean): List<KaraokeSyllable> {
    val weights = parts.map { range -> text.substring(range).count { !it.isWhitespace() }.coerceAtLeast(1) }
    val total = weights.sum().toLong()
    var sung = 0L
    return parts.mapIndexed { index, range ->
        val partStart = start + ((end - start) * sung / total).toInt()
        sung += weights[index]
        val partEnd = start + ((end - start) * sung / total).toInt()
        val content = text.substring(range)
        KaraokeSyllable(
            content = if (trailingSpace && index == parts.lastIndex) "$content " else content,
            start = partStart,
            end = partEnd,
        )
    }
}

private fun isKana(char: Char) = char in '\u3040'..'\u30FF'

private fun isHan(char: Char) = char in '\u3400'..'\u4DBF' || char in '\u4E00'..'\u9FFF' || char in '\uF900'..'\uFAFF'

/** Han characters are read as Japanese when the song uses kana anywhere, as Android does. */
private fun phoneticLanguageTag(text: String, japaneseSong: Boolean): String? = when {
    text.any(::isKana) || (japaneseSong && text.any(::isHan)) -> LyricsPhonetics.JAPANESE
    text.any(::isHan) -> LyricsPhonetics.chineseTag()
    text.any { it in '\uAC00'..'\uD7A3' || it in '\u1100'..'\u11FF' || it in '\u3130'..'\u318F' } -> LyricsPhonetics.KOREAN
    else -> null
}

private const val MAX_LYRICS_OFFSET_MS = 15_000

private fun lyricsOffset(trackId: String): Flow<Int> =
    if (songStartOf(trackId) != null) songLyricsOffset(trackId) else storedLyricsOffset(trackId)

private fun storedLyricsOffset(trackId: String): Flow<Int> =
    SharedDependencies.database.song(trackId)
        .map { it?.song?.lyricsOffset ?: 0 }
        .distinctUntilChanged()
        .catch { emit(0) }

/** Stores the song's lyrics offset, as Android's lyrics menu does; the song is added first when it has no row yet. */
@Throws(Throwable::class)
suspend fun setLyricsOffset(trackId: String, offsetMs: Int) {
    if (songStartOf(trackId) != null) return setSongLyricsOffset(trackId, offsetMs.coerceIn(-MAX_LYRICS_OFFSET_MS, MAX_LYRICS_OFFSET_MS))
    val database = SharedDependencies.database
    if (database.songEntity(trackId) == null) {
        shownMetadata(trackId)?.let { database.insert(it) }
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
            val metadata = shownMetadata(trackId)
            SharedDependencies.lyricsHelper.getAllLyrics(trackId, title, artist, metadata?.duration ?: -1, metadata?.album?.title) {
                add(it.providerName, it.lyrics)
            }
        }
        send(LyricsSearchState(results.value, isLoading = false))
    }.conflate()

internal fun lyricsPreview(lyrics: String): String =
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
    val translations = entries.translations(storedTranslations())
    val lines =
        if (isSynced) {
            entries.toSyncedLines(translations)
        } else {
            entries.indices.filter { entries[it].text.isNotBlank() }.map { LyricLine(-1.0, entries[it].text, translation = translations[it]) }
        }
    return LyricsState(isLoading = false, lines = lines, isSynced = isSynced, provider = provider)
}

/**
 * Android's AccompanistLyrics.toSyncedLyrics: the ends are found before blank lines are dropped, and
 * background vocals with words go under the last line with words, unless a line without words came
 * between; without such a line they are ordinary lines.
 */
internal fun List<LyricsEntry>.toSyncedLines(translations: List<String?>? = null): List<LyricLine> {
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
                translation = (if (translations != null) translations.getOrNull(index) else entry.sourceTranslation)?.takeIf { it.isNotBlank() },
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

/**
 * Each entry's translation, as LyricsTranslationHelper shows it: the selected AI translation, whose lines
 * are the non-blank entries' in order (background ones included), else the lyrics' own; none when off.
 */
internal fun List<LyricsEntry>.translations(stored: StoredTranslations): List<String?> {
    val active = stored.active
    if (active == null) return map { if (stored.shown) it.sourceTranslation else null }
    var next = 0
    return map { entry -> if (entry.text.isBlank()) null else active.lines.getOrNull(next++) ?: entry.sourceTranslation }
}

/** The source's line romanization, else its words' own, joined; none that only repeats the line. */
private fun LyricsEntry.romanization(): String? =
    (sourceRomanization?.takeIf { it.isNotBlank() }
        ?: words.orEmpty().mapNotNull { it.phonetic?.takeIf(String::isNotBlank) }.joinToString(" ").takeIf { it.isNotBlank() })
        ?.takeIf { it.trim() != text.trim() }

private fun LyricsEntry.timedWords(): List<LyricWord> {
    val words = words.orEmpty()
    return words.map { word ->
        val text = if (word.hasTrailingSpace) "${word.text} " else word.text
        LyricWord(text, word.startTime, word.endTime.coerceAtLeast(word.startTime), word.phonetic?.takeIf { it.isNotBlank() })
    }
}
