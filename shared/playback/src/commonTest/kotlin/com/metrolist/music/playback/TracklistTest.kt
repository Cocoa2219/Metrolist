package com.metrolist.music.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TracklistTest {
    private fun titles(text: String, duration: Int = 3600) = parseTracklist(text, duration)?.map { it.startSeconds to it.title }

    private val songs = listOf(0 to "Coldplay - Fix You", 245 to "7 rings", 3605 to "밤편지")

    @Test
    fun `the usual ways to write a tracklist read the same`() {
        listOf(
            "My playlist!\n\n0:00 Coldplay - Fix You\n4:05 7 rings\n1:00:05 밤편지\n\nSubscribe",
            "1. Coldplay - Fix You 0:00\n2. 7 rings 4:05\n3. 밤편지 1:00:05",
            "[00:00] Coldplay - Fix You\n[04:05] 7 rings\n[60:05] 밤편지",
            "01 00:00 - 04:05 | Coldplay - Fix You\n02 04:05 - 1:00:05 | 7 rings\n03 1:00:05 - 1:05:00 | 밤편지",
            "0:00\nColdplay - Fix You\n4:05\n7 rings\n1:00:05\n밤편지",
            "• Coldplay - Fix You (0:00)\n• 7 rings (4:05)\n• 밤편지 (1:00:05)",
            "0:00 Coldplay - Fix You https://youtu.be/abc\n4:05 7 rings\n1:00:05 밤편지",
        ).forEach { assertEquals(songs, titles(it, 4000), it) }
    }

    @Test
    fun `other times are not a tracklist`() {
        assertNull(titles("No times here"))
        assertNull(titles("0:00 A\n3:00 B"))
        // Remarks on moments.
        assertNull(titles("12:34 love this\n15:20 wow\n40:00 crying"))
        // The songs' lengths.
        assertNull(titles("A 3:10\nB 2:45\nC 4:02\nD 3:30"))
    }

    @Test
    fun `times past the end and a second list are left out`() {
        assertEquals(listOf(0, 60, 120), titles("0:00 A\n1:00 B\n2:00 C\n9:00 D\n0:00 X\n1:30 Y", 300)?.map { it.first })
    }

    @Test
    fun `a written list keeps every line and reads back`() {
        val written = parseWrittenTracklist("4:05 B\n0:30 A\n1:00:05 C", 0)
        assertEquals(listOf(30 to "A", 245 to "B", 3605 to "C"), written.map { it.startSeconds to it.title })
        assertEquals(written, parseWrittenTracklist(written.toText(), 0))
    }

    @Test
    fun `next and previous go from song to song`() {
        val list = Tracklist("id", listOf(TracklistEntry(10, "A"), TracklistEntry(100, "B"), TracklistEntry(200, "C")))
        assertEquals(-1, list.indexAt(0.0))
        assertEquals(10, list.nextStart(0.0))
        assertNull(list.previousStart(0.0))
        // A seek that landed just before its target.
        assertEquals(1, list.indexAt(99.5))
        assertEquals(200, list.nextStart(99.5))
        assertEquals(100, list.previousStart(150.0))
        assertEquals(10, list.previousStart(101.0))
        assertNull(list.previousStart(11.0))
        assertNull(list.nextStart(250.0))
    }

    @Test
    fun `a song inside a video has an id and length of its own`() {
        val list = Tracklist("vid-_1", listOf(TracklistEntry(0, "A"), TracklistEntry(100, "B")))
        val video = PlayerTrack("vid-_1", "Mix", "Channel", null, 260.0)
        assertEquals("vid-_1#0" to 100.0, list.song(0, video, 260.0)?.let { it.id to it.durationSeconds })
        assertEquals(160.0, list.song(1, video, 260.0)?.durationSeconds)
        assertEquals(100, songStartOf("vid-_1#100"))
        assertNull(songStartOf("vid-_1"))
    }
}
