package com.metrolist.music.viewmodels

import com.metrolist.music.lyrics.LyricsEntry
import com.metrolist.music.lyrics.WordTimestamp
import com.metrolist.music.ui.component.LyricsListItem
import kotlin.test.Test
import kotlin.test.assertEquals

class MergeLyricsListTest {
    private val head = LyricsEntry.HEAD_LYRICS_ENTRY
    private val first = LyricsEntry(10_000L, "first")
    private val second = LyricsEntry(20_000L, "second", agent = "v2")

    @Test
    fun `blank lines are dropped and keep the original indexes`() {
        assertEquals(
            listOf(LyricsListItem.Line(1, first), LyricsListItem.Line(2, second)),
            mergeLyricsList(listOf(head, first, second), showIntervalIndicator = false),
        )
    }

    @Test
    fun `a gap over four seconds after a blank line gets an indicator`() {
        assertEquals(
            listOf(LyricsListItem.Indicator(0, 10_000L, 0L, 10_000L, null), LyricsListItem.Line(1, first)),
            mergeLyricsList(listOf(head, first), showIntervalIndicator = true),
        )
    }

    @Test
    fun `a line without word timings has no known end so no indicator follows it`() {
        assertEquals(
            listOf(LyricsListItem.Line(0, first), LyricsListItem.Line(1, second)),
            mergeLyricsList(listOf(first, second), showIntervalIndicator = true),
        )
    }

    @Test
    fun `the gap is measured from the end of the last word`() {
        val timed = first.copy(words = listOf(WordTimestamp("first", 10.0, 12.5)))
        assertEquals(
            listOf(
                LyricsListItem.Line(0, timed),
                LyricsListItem.Indicator(0, 7_500L, 12_500L, 20_000L, "v2"),
                LyricsListItem.Line(1, second),
            ),
            mergeLyricsList(listOf(timed, second), showIntervalIndicator = true),
        )
    }
}
