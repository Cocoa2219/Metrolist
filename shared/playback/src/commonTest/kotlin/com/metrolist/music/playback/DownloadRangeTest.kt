package com.metrolist.music.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DownloadRangeTest {
    @Test
    fun `ranges cover the file once and end with it`() {
        val ranges = generateSequence(nextDownloadRange(0, 4, 10)) { nextDownloadRange(it.last + 1, 4, 10) }.toList()
        assertEquals(listOf(0L..3L, 4L..7L, 8L..9L), ranges)
    }

    @Test
    fun `a file of exactly one chunk is one range`() {
        assertEquals(0L..3L, nextDownloadRange(0, 4, 4))
        assertNull(nextDownloadRange(4, 4, 4))
    }

    @Test
    fun `an empty file has no range`() {
        assertNull(nextDownloadRange(0, 4, 0))
    }

    @Test
    fun `an unknown length asks for full chunks`() {
        assertEquals(8L..11L, nextDownloadRange(8, 4, null))
    }
}
