package com.metrolist.music.playback

import kotlin.test.Test
import kotlin.test.assertEquals

class PlayTimeTrackerTest {
    private val reached = mutableListOf<String>()
    private val finished = mutableListOf<Pair<String, Long>>()
    private var threshold = 30_000L
    private val tracker = PlayTimeTracker({ threshold }, { reached += it }, { id, ms -> finished += id to ms })

    @Test
    fun `pauses and loading do not count`() {
        tracker.update("a", isPlaying = false, nowMs = 0)
        tracker.update("a", isPlaying = true, nowMs = 5_000)
        tracker.update("a", isPlaying = false, nowMs = 15_000)
        tracker.update("a", isPlaying = true, nowMs = 60_000)
        tracker.update("b", isPlaying = false, nowMs = 65_000)

        assertEquals(listOf("a" to 15_000L), finished)
        assertEquals(emptyList(), reached)
    }

    @Test
    fun `threshold is reported once per listen`() {
        tracker.update("a", isPlaying = true, nowMs = 0)
        tracker.update("a", isPlaying = true, nowMs = 29_999)
        assertEquals(emptyList(), reached)
        tracker.update("a", isPlaying = true, nowMs = 30_000)
        tracker.update("a", isPlaying = true, nowMs = 40_000)
        tracker.update("a", isPlaying = false, nowMs = 50_000)
        assertEquals(listOf("a"), reached)

        tracker.finish(55_000)
        assertEquals(listOf("a" to 50_000L), finished)
    }

    @Test
    fun `finish starts a new listen of the same track`() {
        tracker.update("a", isPlaying = true, nowMs = 0)
        tracker.finish(40_000)
        tracker.update("a", isPlaying = true, nowMs = 40_000)
        tracker.update("a", isPlaying = true, nowMs = 75_000)
        tracker.update(null, isPlaying = false, nowMs = 80_000)

        assertEquals(listOf("a", "a"), reached)
        assertEquals(listOf("a" to 40_000L, "a" to 40_000L), finished)
    }

    @Test
    fun `a track that never played leaves nothing`() {
        tracker.update("a", isPlaying = false, nowMs = 0)
        tracker.update("b", isPlaying = false, nowMs = 10_000)
        tracker.finish(20_000)
        tracker.finish(30_000)

        assertEquals(emptyList(), finished)
        assertEquals(emptyList(), reached)
    }

    @Test
    fun `a zero threshold waits for some play time`() {
        threshold = 0
        tracker.update("a", isPlaying = true, nowMs = 0)
        assertEquals(emptyList(), reached)
        tracker.update("a", isPlaying = true, nowMs = 500)
        assertEquals(listOf("a"), reached)
    }
}
