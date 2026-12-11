package com.metrolist.music.viewmodels

import com.metrolist.music.core.localDateTimeOf
import kotlin.test.Test
import kotlin.test.assertEquals

class DateAgoTest {
    // Wednesday 2026-12-09: this week starts on Monday the 7th and last week on November 30th.
    private val today = localDateTimeOf(2026, 12, 9)

    @Test
    fun `days are grouped like the history screen expects`() {
        assertEquals(DateAgo.Today, dateAgoOf(localDateTimeOf(2026, 12, 9, 23, 59), today))
        assertEquals(DateAgo.Yesterday, dateAgoOf(localDateTimeOf(2026, 12, 8, 0, 0), today))
        assertEquals(DateAgo.ThisWeek, dateAgoOf(localDateTimeOf(2026, 12, 7, 12, 0), today))
        assertEquals(DateAgo.LastWeek, dateAgoOf(localDateTimeOf(2026, 12, 6, 23, 59), today))
        assertEquals(DateAgo.LastWeek, dateAgoOf(localDateTimeOf(2026, 11, 30), today))
        assertEquals(DateAgo.Other(localDateTimeOf(2026, 11, 1)), dateAgoOf(localDateTimeOf(2026, 11, 29, 8, 30), today))
    }

    @Test
    fun `yesterday wins over last week on a Monday`() {
        val monday = localDateTimeOf(2026, 12, 7)
        assertEquals(DateAgo.Yesterday, dateAgoOf(localDateTimeOf(2026, 12, 6, 10, 0), monday))
        assertEquals(DateAgo.LastWeek, dateAgoOf(localDateTimeOf(2026, 12, 5, 10, 0), monday))
    }
}
