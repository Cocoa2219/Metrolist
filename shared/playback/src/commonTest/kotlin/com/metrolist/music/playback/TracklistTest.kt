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

    private val video = PlayerTrack("vid-_1", "Mix", "Channel", "art", 600.0)
    private val before = PlayerTrack("b", "B", null, null)
    private val after = PlayerTrack("a", "A", null, null)
    private val parts = listOf(TracklistEntry(0, "Coldplay - Fix You"), TracklistEntry(100, "Interlude"), TracklistEntry(300, "IU - Blueming")).toSongs(video, 600.0)

    @Test
    fun `an entry is a track with an id and length and names of its own`() {
        assertEquals(listOf("vid-_1#0", "vid-_1#100", "vid-_1#300"), parts.map { it.id })
        assertEquals(listOf(100.0, 200.0, 300.0), parts.map { it.durationSeconds })
        assertEquals(listOf("Fix You" to "Coldplay", "Interlude" to "Channel", "Blueming" to "IU"), parts.map { it.title to it.artist })
        assertEquals(listOf("Mix", "Mix", "Mix"), parts.map { it.album })
        assertEquals(listOf("vid-_1", "vid-_1"), listOf(parts[1].streamId, video.streamId))
        // As the queue file and the library give it back.
        assertEquals(parts[2], parts[2].toMediaMetadata().toPlayerTrack())
        assertNull(parts[0].albumId)
    }

    @Test
    fun `names the other way round are told by the artist who comes again`() {
        val songs = listOf("As It Was - Stereo Dub", "Angels - Sarah Menescal", "Creep - Stereo Dub").mapIndexed { i, t -> TracklistEntry(i * 100, t) }
        assertEquals(listOf("Stereo Dub", "Sarah Menescal", "Stereo Dub"), songs.toSongs(video, 600.0).map { it.artist })
    }

    @Test
    fun `splitting the playing video keeps its place and the queue around it`() {
        val state = PlayerState(listOf(before, video, after), index = 1, positionSeconds = 130.0, durationSeconds = 600.0)
        val split = state.withSplit(parts)
        assertEquals(listOf("b", "vid-_1#0", "vid-_1#100", "vid-_1#300", "a"), split.queue.map { it.id })
        assertEquals(Triple(2, 30.0, 200.0), Triple(split.index, split.positionSeconds, split.durationSeconds))
        // One that waits in the queue.
        val waiting = state.copy(index = 2).withSplit(parts, at = 1)
        assertEquals("a" to 130.0, waiting.current?.id to waiting.positionSeconds)
        // Not the songs of another video.
        assertEquals(state.copy(index = 0), state.copy(index = 0).withSplit(parts))
    }

    @Test
    fun `others see the video whole`() {
        val state = PlayerState(listOf(before, video, after), index = 1, positionSeconds = 130.0, durationSeconds = 600.0)
        val split = state.withSplit(parts)
        fun joined(tracks: List<PlayerTrack>) = JoinedQueue(tracks) { video }
        assertEquals(state, split.whole(joined(split.queue), joined(split.unshuffledQueue)))
        val last = split.copy(index = 4, positionSeconds = 5.0, durationSeconds = 50.0)
        assertEquals(2 to 5.0, last.whole(joined(last.queue), joined(emptyList())).let { it.index to it.positionSeconds })
    }

    @Test
    fun `turning shuffle off brings the songs back in order`() {
        val shuffled = PlayerState(listOf(video, after, before), index = 0, shuffle = true, unshuffledQueue = listOf(before, video, after))
        val restored = shuffled.withSplit(parts).withShuffle(false)
        assertEquals(listOf("b", "vid-_1#0", "vid-_1#100", "vid-_1#300", "a"), restored.queue.map { it.id })
        assertEquals("vid-_1#0", restored.current?.id)
    }
}
