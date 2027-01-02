package com.metrolist.music.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class QueueTreeTest {
    private fun track(id: String) = PlayerTrack(id, id, null, null)

    private fun tree(vararg ids: String, folded: Set<String> = emptySet()) = queueTree(ids.map(::track), folded) { track(it.streamId) }

    /** Videos in brackets with their number of songs. */
    private fun List<QueueTreeRow>.text() = joinToString(" ") { if (it.isVideo) "[${it.track.id}:${it.count}]" else it.track.id }

    private fun drop(ids: List<String>, from: Int, to: Int): String {
        val tracks = ids.map(::track)
        val move = moveInTree(tree(*ids.toTypedArray()), from, to) ?: return "-"
        return movedTracks(tracks, move).joinToString(" ") { it.id }
    }

    @Test
    fun `songs side by side share a video and one apart has its own`() {
        val rows = tree("v#0", "v#10", "a", "v#20", "w#0", "w#5")
        assertEquals("[v:2] v#0 v#10 a [v:1] v#20 [w:2] w#0 w#5", rows.text())
        assertEquals(listOf(0, 0, 1, 2, 3, 3, 4, 4, 5), rows.map { it.index })
        assertEquals(rows.size, rows.map { it.id }.distinct().size)
        assertEquals("v#0 v#20 w#0", rows.filter { it.isFirst }.joinToString(" ") { it.track.id })
        assertEquals("v#10 v#20 w#5", rows.filter { it.isLast }.joinToString(" ") { it.track.id })
        assertEquals("", tree().text())
    }

    @Test
    fun `a folded video hides its songs only`() {
        val open = tree("v#0", "a", "v#0")
        val rows = tree("v#0", "a", "v#0", folded = setOf(open[0].id))
        assertEquals("[v:1] a [v:1] v#0", rows.text())
        assertEquals(open.takeLast(3).map { it.id }, rows.takeLast(3).map { it.id })
    }

    @Test
    fun `a video is moved with its songs and a song alone`() {
        val ids = listOf("v#0", "v#10", "a", "b")
        // Rows: [v] v#0 v#10 a b
        assertEquals("a v#0 v#10 b", drop(ids, from = 0, to = 4))
        assertEquals("a b v#0 v#10", drop(ids, from = 0, to = 5))
        assertEquals("v#10 a v#0 b", drop(ids, from = 1, to = 4))
        assertEquals("b v#0 v#10 a", drop(ids, from = 4, to = 0))
        // Between two songs of a video, which are apart from then on.
        assertEquals("v#0 b v#10 a", drop(ids, from = 4, to = 2))
        assertEquals("-", drop(ids, from = 0, to = 2))
    }

    @Test
    fun `moving keeps the current track and refuses what is not there`() {
        val state = PlayerState(listOf("p", "v#0", "v#10", "a").map(::track), index = 0)
        val moved = state.withMoved(QueueMove(1, 2, 4))
        assertEquals(listOf("p", "a", "v#0", "v#10"), moved.queue.map { it.id })
        assertEquals("p", moved.current?.id)
        assertEquals("v#0", state.copy(index = 1).withMoved(QueueMove(1, 2, 4)).current?.id)
        assertEquals(state, state.withMoved(QueueMove(3, 2, 0)))
        assertNull(moveInTree(emptyList(), 0, 0))
    }

    @Test
    fun `a radio leaves the rest of the playing video`() {
        fun radio(vararg ids: String) = PlayerState(ids.map(::track), index = 1).withRadio(listOf(track("r"))).queue.joinToString(" ") { it.id }
        assertEquals("w#0 v#0 v#10 v#20 r", radio("w#0", "v#0", "v#10", "a", "v#20", "w#5"))
        assertEquals("a b r", radio("a", "b", "v#0", "c"))
    }
}
