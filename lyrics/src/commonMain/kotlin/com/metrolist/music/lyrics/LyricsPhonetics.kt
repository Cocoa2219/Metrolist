/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

// Adapted from the Accompanist sample's AndroidPhoneticProvider
// (https://github.com/6xingyv/accompanist-lyrics-ui, Apache-2.0).

package com.metrolist.music.lyrics

import kotlinx.atomicfu.locks.synchronized
import kotlinx.atomicfu.locks.SynchronizedObject
import com.metrolist.music.core.LruCache
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.constants.ChineseReading
import com.mocharealm.accompanist.lyrics.core.model.karaoke.PhoneticLevel
import com.mocharealm.accompanist.lyrics.core.utils.PhoneticProjection
import com.mocharealm.accompanist.lyrics.core.utils.PhoneticProvider
import com.mocharealm.accompanist.lyrics.core.utils.PhoneticRequest
import com.mocharealm.accompanist.lyrics.core.utils.PhoneticResponse
import com.mocharealm.accompanist.lyrics.phonetics.AsciiFormatter
import com.mocharealm.accompanist.lyrics.phonetics.CjkPhoneticProfile
import com.mocharealm.accompanist.lyrics.phonetics.FormatOptions
import com.mocharealm.accompanist.lyrics.phonetics.LanguageHint
import com.mocharealm.accompanist.lyrics.phonetics.LanguageResolver
import com.mocharealm.accompanist.lyrics.phonetics.LanguageResult
import com.mocharealm.accompanist.lyrics.phonetics.PackLoader
import com.mocharealm.accompanist.lyrics.phonetics.ParseOptions
import com.mocharealm.accompanist.lyrics.phonetics.ParseWorkspace
import com.mocharealm.accompanist.lyrics.phonetics.PhoneticEngine
import com.mocharealm.accompanist.lyrics.phonetics.PhoneticProfile
import com.mocharealm.accompanist.lyrics.phonetics.PhoneticSpan
import com.mocharealm.accompanist.lyrics.phonetics.Pronunciation
import com.mocharealm.accompanist.lyrics.phonetics.PronunciationFormatter
import com.mocharealm.accompanist.lyrics.phonetics.ReadingCandidate
import com.mocharealm.accompanist.lyrics.phonetics.ReadingUnit
import com.mocharealm.accompanist.lyrics.phonetics.Resolution
import com.mocharealm.accompanist.lyrics.phonetics.SharedPackLoader
import com.mocharealm.accompanist.lyrics.phonetics.TextRange
import com.mocharealm.accompanist.lyrics.phonetics.isHangulCodePoint

/**
 * Dictionary-based readings for Japanese and Chinese, and ICU transliteration for Korean.
 * Language packs are memory-mapped from the APK on first use, so idle languages cost nothing.
 *
 * As a [PhoneticProvider] it only captions text that carries a language hint, which is how
 * callers choose the lines whose language the user enabled for romanization.
 */
object LyricsPhonetics : PhoneticProvider {
    const val KOREAN = "ko"
    const val JAPANESE = "ja"

    private val lock = SynchronizedObject()

    @kotlin.concurrent.Volatile private var loader: PackLoader? = null

    @kotlin.concurrent.Volatile var chineseReading: ChineseReading = ChineseReading.MANDARIN

    @kotlin.concurrent.Volatile private var languages: ((PackLoader) -> List<LanguageResolver>)? = null

    /**
     * [languages] builds the dictionary readings from the data packs the calling app ships (the phone bundles
     * Mandarin, Cantonese and Japanese; the watch only Japanese). Korean needs no pack.
     */
    fun initialize(
        context: PlatformContext,
        languages: (PackLoader) -> List<LanguageResolver>,
    ) = initialize(platformPackLoader(context), languages)

    internal fun initialize(
        packs: PackLoader,
        languages: (PackLoader) -> List<LanguageResolver>,
    ) {
        synchronized(lock) {
            if (loader == null) loader = SharedPackLoader(packs)
            if (this.languages == null) this.languages = languages
        }
    }

    private val engine by lazy {
        val packs = checkNotNull(loader) { "LyricsPhonetics.initialize must be called first" }
        val cjk = CjkPhoneticProfile(checkNotNull(languages)(packs))
        PhoneticEngine(profiles = listOf(cjk, HangulProfile))
    }

    /** Line captions keep Latin words and punctuation, since they may replace the original line. */
    private val lineFormatter = AsciiFormatter(FormatOptions(), listOf(HangulFormatter))

    /** Syllable captions keep Latin words too, so a mixed line is romanized throughout. */
    private val syllableFormatter = lineFormatter

    fun chineseTag(): String = chineseReading.languageTag

    /** Romanizes a whole line; [languageTag] decides how Han characters are read. */
    fun romanize(text: String, languageTag: String?): String {
        if (text.isBlank()) return text
        val hints = languageTag?.let { listOf(LanguageHint(TextRange(0, text.length), it)) }.orEmpty()
        return lineFormatter.format(engine.parse(text, ParseOptions(hints = hints))).latin
    }

    private class WordSplit(val ranges: List<IntRange>?)

    private val wordSplits = LruCache<Pair<String, String>, WordSplit>(512)

    /**
     * Splits [text] into words that each read on their own, so a long timed piece can carry a caption
     * per word. Particles and inflections of up to two kana stay with the word before them, and
     * punctuation and spaces with the text before them. Null when [text] stays one word.
     */
    fun wordRanges(text: String, languageTag: String): List<IntRange>? {
        if (text.isBlank()) return null
        val key = text to languageTag
        wordSplits[key]?.let { return it.ranges }
        val parsed = engine.parse(text, ParseOptions(hints = listOf(LanguageHint(TextRange(0, text.length), languageTag))))
        val whole = TextRange(0, text.length)
        // A word is cut only where both sides still read exactly as in the whole caption.
        fun readsApart(cut: Int) =
            syllableFormatter.formatRanges(parsed, listOf(TextRange(0, cut), TextRange(cut, whole.end))) != null
        val bounds = mutableListOf(0)
        for (span in parsed.spans) {
            val cut = span.range.start
            if (cut == 0 || span.resolution == Resolution.PASSTHROUGH || span.range.isShortKana(text)) continue
            if (text.substring(bounds.last(), cut).isBlank() || !readsApart(cut)) continue
            bounds += cut
        }
        bounds += whole.end
        val ranges = bounds.zipWithNext { start, end -> TextRange(start, end) }
        val result = ranges.takeIf { it.size > 1 && syllableFormatter.formatRanges(parsed, it) != null }
            ?.map { it.start until it.end }
        wordSplits[key] = WordSplit(result)
        return result
    }

    private fun TextRange.isShortKana(text: String) =
        end - start <= 2 && (start until end).all { text[it] in '\u3041'..'\u309F' }

    /** Hiragana [reading] of the kanji in [start] until [end] of a line. */
    data class Furigana(val start: Int, val end: Int, val reading: String)

    private val furiganaCache = LruCache<String, List<Furigana>>(512)

    /**
     * Readings of each kanji run in Japanese [text]. Kana inside a word is matched against its reading,
     * so \u6C17\u3065\u3044\u305F reads \u304D over \u6C17 alone; a word whose kana cannot be matched is read as a whole.
     */
    fun furigana(text: String): List<Furigana> {
        if (text.none(::isKanji)) return emptyList()
        furiganaCache[text]?.let { return it }
        val parsed = engine.parse(text, ParseOptions(hints = listOf(LanguageHint(TextRange(0, text.length), JAPANESE))))
        val result = buildList {
            for (span in parsed.spans) for (unit in span.selected?.pronunciation?.units.orEmpty()) {
                val range = unit.sourceRange ?: continue
                val reading = unit.value.toHiragana()
                if ((range.start until range.end).none { isKanji(text[it]) } || reading.any(::isKanji)) continue
                addAll(alignReading(text, range.start, range.end, reading))
            }
        }
        furiganaCache[text] = result
        return result
    }

    private fun isKanji(char: Char) =
        char in '\u4E00'..'\u9FFF' || char in '\u3400'..'\u4DBF' || char in '\uF900'..'\uFAFF' || char == '\u3005' || char == '\u30F6'

    private fun String.toHiragana() = map { if (it in '\u30A1'..'\u30F6') it - 0x60 else it }.joinToString("")

    /** Splits [reading] of text[start, end) at its kana, leaving one reading per kanji run. */
    private fun alignReading(text: String, start: Int, end: Int, reading: String): List<Furigana> {
        val runs = mutableListOf<IntRange>()
        var index = start
        while (index < end) {
            val kanji = isKanji(text[index])
            val from = index
            while (index < end && isKanji(text[index]) == kanji) index++
            runs += from until index
        }
        val pattern = runs.joinToString("", "^", "$") { run ->
            if (isKanji(text[run.first])) "(.+?)" else Regex.escape(text.substring(run.first, run.last + 1).toHiragana())
        }
        val match = Regex(pattern).find(reading)
        if (match == null) {
            // Unmatched kana (a reading the dictionary spells differently) leaves the word read as a whole.
            val first = (start until end).first { isKanji(text[it]) }
            val last = (start until end).last { isKanji(text[it]) }
            val prefix = text.substring(start, first).toHiragana()
            val suffix = text.substring(last + 1, end).toHiragana()
            val core = reading.removePrefix(prefix).removeSuffix(suffix).ifEmpty { return emptyList() }
            return listOf(Furigana(first, last + 1, core))
        }
        return runs.filter { isKanji(text[it.first]) }.mapIndexed { group, run ->
            Furigana(run.first, run.last + 1, match.groupValues[group + 1])
        }
    }

    override val phoneticLevel = PhoneticLevel.LINE

    override fun getPhonetic(string: String): String = getPhonetic(string, null)

    override fun getPhonetic(string: String, languageTag: String?): String =
        languageTag?.let { romanize(string, it) }.orEmpty()

    override fun resolve(request: PhoneticRequest): PhoneticResponse {
        if (request.hints.isEmpty()) return PhoneticResponse(null)
        val parsed = engine.parse(
            request.text,
            ParseOptions(hints = request.hints.map { LanguageHint(TextRange(it.range.start, it.range.end), it.languageTag) }),
        )
        val ranges = request.projectionRanges.map { TextRange(it.start, it.end) }
        val complete = ranges.firstOrNull()?.start == 0 && ranges.lastOrNull()?.end == request.text.length &&
            ranges.zipWithNext().all { (a, b) -> a.end == b.start }
        // Read apart: a syllable that cuts one of the engine's words ("躊躇" of "躊躇った") is read together
        // with the ones after it, the reading on the first. One unaligned syllable would drop the whole line.
        fun readApart(): List<PhoneticProjection> {
            val projections = ArrayList<PhoneticProjection>(ranges.size)
            var i = 0
            while (i < ranges.size) {
                var j = i
                var latin = syllableFormatter.formatRange(parsed, ranges[i])
                // "_" ends a reading cut before a small tsu ("a_" of "あっ"): read on with the next one too.
                while ((latin == null || latin.endsWith('_')) && j + 1 < ranges.size && ranges[j].end == ranges[j + 1].start) {
                    j++
                    latin = syllableFormatter.formatRange(parsed, TextRange(ranges[i].start, ranges[j].end))
                }
                projections += PhoneticProjection(latin?.ifBlank { null })
                repeat(j - i) { projections += PhoneticProjection(null) }
                i = j + 1
            }
            return projections
        }
        val projections = when {
            ranges.isEmpty() -> emptyList()
            complete -> syllableFormatter.formatRanges(parsed, ranges)
                ?.map { PhoneticProjection(it.latin.ifBlank { null }, separatorBefore = it.separatorBefore) }
                ?: readApart()
            else -> readApart()
        }
        return PhoneticResponse(syllableFormatter.format(parsed).latin.ifBlank { null }, projections)
    }

    private fun romanizeHangul(text: String): String =
        icuHangulToLatin(text)?.lowercase() ?: LyricsUtils.romanizeHangulRules(text)

    /** Keeps each Hangul run whole; ICU has no per-character alignment, so it only formats runs. */
    private object HangulProfile : PhoneticProfile {
        override fun matches(codePoint: Int): Boolean = isHangulCodePoint(codePoint)

        override fun resolve(text: String, range: TextRange, options: ParseOptions, workspace: ParseWorkspace): LanguageResult {
            val reading = ReadingCandidate(
                Pronunciation(null, listOf(ReadingUnit(range.textIn(text), sourceRange = range)), notation = NOTATION, languageTag = KOREAN),
                sourceIds = listOf("android-icu"),
            )
            return LanguageResult(listOf(PhoneticSpan(range, null, Resolution.RESOLVED, reading, listOf(reading))))
        }
    }

    private object HangulFormatter : PronunciationFormatter {
        override val notation = NOTATION
        override fun format(pronunciation: Pronunciation, options: FormatOptions): String =
            romanizeHangul(pronunciation.units.joinToString("") { it.value })
    }

    private const val NOTATION = "hangul"
}

/** Reads the language packs the app bundles. */
internal expect fun platformPackLoader(context: PlatformContext): PackLoader

/** ICU's "Hangul-Latin; Latin-ASCII" transliteration, or null where the platform has none. */
internal expect fun icuHangulToLatin(text: String): String?
