package com.metrolist.music.playback

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlayerStateTest {
    private fun track(id: String) = PlayerTrack(id, id, null, null)

    private fun state(ids: String, index: Int) = PlayerState(queue = ids.map { track(it.toString()) }, index = index)

    private val PlayerState.ids get() = queue.joinToString("") { it.id }

    @Test
    fun playNextAndAddToQueue() {
        val state = state("abc", 1).withPlayNext(listOf(track("x"))).withAdded(listOf(track("y")))
        assertEquals("abxcy", state.ids)
        assertEquals("b", state.current?.id)
    }

    @Test
    fun movingKeepsTheCurrentTrack() {
        assertEquals("b", state("abcd", 1).withMoved(3, 0).also { assertEquals("dabc", it.ids) }.current?.id)
        assertEquals("b", state("abcd", 1).withMoved(0, 2).also { assertEquals("bcad", it.ids) }.current?.id)
        assertEquals("b", state("abcd", 1).withMoved(1, 3).also { assertEquals("acdb", it.ids) }.current?.id)
        assertEquals("b", state("abcd", 1).withMoved(2, 3).current?.id)
        assertEquals("abcd", state("abcd", 1).withMoved(2, 9).ids)
    }

    @Test
    fun removing() {
        assertEquals("c", state("abcd", 2).withRemoved(0).current?.id)
        assertEquals("d", state("abcd", 2).withRemoved(2).current?.id)
        assertEquals("c", state("abcd", 3).withRemoved(3).current?.id)
        assertNull(state("a", 0).withRemoved(0).current)
        assertEquals("ab", state("abcd", 1).withUpcomingCleared().ids)
    }

    @Test
    fun insertingUndoesRemoving() {
        for (at in 0..3) {
            val before = state("abcd", 2)
            val after = before.withRemoved(at).withInserted(at, before.queue[at])
            assertEquals("abcd", after.ids)
            assertEquals(if (at == 2) "d" else "c", after.current?.id)
        }
    }

    @Test
    fun nextIndexFollowsRepeatMode() {
        assertEquals(1, state("ab", 0).nextIndex(userInitiated = false))
        assertNull(state("ab", 1).nextIndex(userInitiated = false))
        assertEquals(0, state("ab", 1).copy(repeatMode = RepeatMode.ALL).nextIndex(userInitiated = false))
        assertEquals(1, state("ab", 1).copy(repeatMode = RepeatMode.ONE).nextIndex(userInitiated = false))
        assertEquals(0, state("ab", 1).copy(repeatMode = RepeatMode.ONE).nextIndex(userInitiated = true))
        assertNull(PlayerState().nextIndex(userInitiated = true))
    }

    @Test
    fun autoplayContinuesTheQueue() {
        val state = state("ab", 1).copy(autoplayQueue = listOf(track("x"), track("y"))).withAutoplayAppended()
        assertEquals("abxy", state.ids)
        assertEquals(2, state.nextIndex(userInitiated = false))
    }

    @Test
    fun shuffleKeepsPlayedTracksAndRestoresTheOrder() {
        val shuffled = state("abcdefgh", 2).withShuffle(true, Random(1))
        assertEquals("abc", shuffled.ids.take(3))
        assertEquals("defgh", shuffled.ids.drop(3).toList().sorted().joinToString(""))
        assertEquals("c", shuffled.current?.id)

        val edited = shuffled.withAdded(listOf(track("x"))).withRemoved(0).let { it.copy(index = 4) }
        val playing = edited.current?.id
        val restored = edited.withShuffle(false)
        assertEquals("bcdefghx", restored.ids)
        assertEquals(playing, restored.current?.id)
    }

    @Test
    fun favourites() {
        val state = state("a", 0).withFavouriteToggled("a")
        assertEquals(true, state.isCurrentFavourite)
        assertEquals(false, state.withFavouriteToggled("a").isCurrentFavourite)
    }
}
