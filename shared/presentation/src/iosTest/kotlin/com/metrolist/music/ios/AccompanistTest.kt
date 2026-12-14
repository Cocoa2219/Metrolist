package com.metrolist.music.ios

import com.metrolist.music.lyrics.LyricsEntry
import com.metrolist.music.lyrics.StoredTranslation
import com.metrolist.music.lyrics.StoredTranslations
import com.metrolist.music.lyrics.WordTimestamp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AccompanistTest {
    @Test
    fun holdsSmallBackwardCorrections() {
        assertEquals(10_000L, heldPosition(10_000, 9_990, jump = false))
        assertEquals(10_016L, heldPosition(10_000, 10_016, jump = false))
        assertEquals(9_000L, heldPosition(10_000, 9_000, jump = false))
    }

    @Test
    fun followsJumpsAndLargeBackwardSteps() {
        assertEquals(9_990L, heldPosition(10_000, 9_990, jump = true))
        assertEquals(2_000L, heldPosition(10_000, 2_000, jump = false))
        assertEquals(0L, heldPosition(10_000, -50, jump = true))
    }

    @Test
    fun breathesThroughATenSecondBreak() {
        val dots = BreathingDots(10_000.0)
        assertEquals(0.4, dots.scale(1500.0), 1e-6)
        assertEquals(0.5, dots.alpha(1500.0), 1e-6)
        assertEquals(0.8, dots.scale(3000.0), 1e-6)
        assertEquals(1.0, dots.scale(4200.0), 1e-6)
        assertEquals(0.8, dots.scale(5400.0), 1e-6)
        assertEquals(0.6, dots.scale(8100.0), 1e-6)
        assertEquals(1.0, dots.scale(9700.0), 1e-6)
        assertEquals(0.5, dots.scale(9900.0), 1e-6)
        assertEquals(0.6, dots.dotAlpha(0, 4133.333333), 1e-4)
        assertEquals(0.2, dots.dotAlpha(1, 4133.333333), 1e-4)
        assertEquals(1.0, dots.dotAlpha(2, 9800.0), 1e-6)
        assertEquals(0.5, dots.visibility(110.0), 1e-6)
        assertEquals(0.5, dots.visibility(9890.0), 1e-6)
    }

    @Test
    fun skipsBreathingInAShortBreak() {
        val dots = BreathingDots(6_000.0)
        assertEquals(1.0, dots.scale(2812.4), 1e-3)
        assertEquals(1.0, dots.scale(5700.0), 1e-6)
    }

    @Test
    fun nestsBackgroundVocalsAsWritten() {
        val lines =
            listOf(
                LyricsEntry.HEAD_LYRICS_ENTRY,
                LyricsEntry(1000, "Hello there", listOf(WordTimestamp("Hello", 1.0, 1.5), WordTimestamp("there", 1.5, 2.0)), agent = "v2"),
                LyricsEntry(1800, "(oh)", listOf(WordTimestamp("(oh)", 1.8, 2.4)), isBackground = true),
                LyricsEntry(9000, ""),
                LyricsEntry(9000, "Plain line"),
            ).toSyncedLines()
        assertEquals(2, lines.size)
        assertEquals(listOf("Hello ", "there "), lines[0].words.map { it.text })
        assertEquals(2.0, lines[0].endSeconds)
        val background = lines[0].background.single()
        assertEquals("(oh)", background.text)
        assertEquals(listOf("(oh) "), background.words.map { it.text })
        assertTrue(background.isEnd)
        assertEquals(14.0, lines[1].endSeconds)
    }

    @Test
    fun putsAiTranslationsOnTheNonBlankLinesInOrder() {
        val entries =
            listOf(
                LyricsEntry.HEAD_LYRICS_ENTRY,
                LyricsEntry(1000, "Hello there", listOf(WordTimestamp("Hello", 1.0, 1.5), WordTimestamp("there", 1.5, 2.0))),
                LyricsEntry(1800, "(oh)", listOf(WordTimestamp("(oh)", 1.8, 2.4)), isBackground = true),
                LyricsEntry(9000, ""),
                LyricsEntry(9000, "Plain line"),
            )
        val stored = StoredTranslations(listOf(StoredTranslation("ko", "Literal", listOf("안녕", "(오)", "평범한 줄"))), selected = 0)
        val lines = entries.toSyncedLines(entries.translations(stored))
        assertEquals("안녕", lines[0].translation)
        assertEquals("(오)", lines[0].background.single().translation)
        assertEquals("평범한 줄", lines[1].translation)
        val off = entries.toSyncedLines(entries.translations(stored.copy(shown = false)))
        assertEquals(null, off[0].translation)
    }
}
