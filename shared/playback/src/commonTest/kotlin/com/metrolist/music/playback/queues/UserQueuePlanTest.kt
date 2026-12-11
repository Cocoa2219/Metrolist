package com.metrolist.music.playback.queues

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UserQueuePlanTest {
    private val n = QueueSection.NONE
    private val q = QueueSection.QUEUED
    private val p = QueueSection.PLAYED

    /** Original indices in their physical order once the plan's moves are applied. */
    private fun UserQueuePlan.layout(count: Int): List<Int> {
        val items = MutableList(count) { it }
        moves.forEach { (from, to) -> items.add(to, items.removeAt(from)) }
        return items
    }

    /** Original indices in the planned playback order. */
    private fun UserQueuePlan.playback(count: Int): List<Int> {
        val items = layout(count)
        return checkNotNull(shuffleOrder).map { items[it] }
    }

    @Test
    fun `no current item leaves everything alone`() {
        val plan = planUserQueue(intArrayOf(0, 1, 2), intArrayOf(n, q, n), current = -1, anchor = 1, shuffleEnabled = true)
        assertTrue(plan.moves.isEmpty())
        assertTrue(plan.markPlayed.isEmpty())
        assertNull(plan.shuffleOrder)
        assertEquals(1, plan.anchorIndex)
    }

    @Test
    fun `anchor out of range leaves everything alone`() {
        val plan = planUserQueue(intArrayOf(0, 1), intArrayOf(n, q), current = 0, anchor = 2, shuffleEnabled = false)
        assertTrue(plan.moves.isEmpty())
        assertEquals(2, plan.anchorIndex)
    }

    @Test
    fun `queue already after the current item needs no move`() {
        val plan = planUserQueue(intArrayOf(0, 1, 2, 3), intArrayOf(n, q, q, n), current = 0, anchor = 0, shuffleEnabled = false)
        assertTrue(plan.moves.isEmpty())
        assertNull(plan.shuffleOrder)
        assertEquals(0, plan.anchorIndex)
    }

    @Test
    fun `queued items from both sides are gathered after the anchor in physical order`() {
        val sections = intArrayOf(q, n, n, n, q, q)
        val plan = planUserQueue(IntArray(6) { it }, sections, current = 2, anchor = 2, shuffleEnabled = false)
        assertEquals(listOf(1, 2, 0, 4, 5, 3), plan.layout(6))
        assertEquals(1, plan.anchorIndex)
    }

    @Test
    fun `queue follows an anchor that is not the current item`() {
        val sections = intArrayOf(n, q, n, n, n)
        val plan = planUserQueue(IntArray(5) { it }, sections, current = 0, anchor = 3, shuffleEnabled = false)
        assertEquals(listOf(0, 2, 3, 1, 4), plan.layout(5))
        assertEquals(2, plan.anchorIndex)
    }

    @Test
    fun `a queued current item stays in place`() {
        val sections = intArrayOf(n, q, n, q)
        val plan = planUserQueue(IntArray(4) { it }, sections, current = 1, anchor = 1, shuffleEnabled = false)
        assertEquals(listOf(0, 1, 3, 2), plan.layout(4))
    }

    @Test
    fun `consumeHistory marks queued items behind the current one as played and does not move them`() {
        val sections = intArrayOf(q, q, n, q)
        val plan =
            planUserQueue(IntArray(4) { it }, sections, current = 2, anchor = 2, shuffleEnabled = false, consumeHistory = true)
        assertEquals(listOf(0, 1), plan.markPlayed)
        assertTrue(plan.moves.isEmpty())
        assertEquals(2, plan.anchorIndex)
    }

    @Test
    fun `shuffle keeps history and context order around the queue`() {
        val order = intArrayOf(3, 0, 4, 1, 2)
        val sections = intArrayOf(n, q, n, n, q)
        val plan = planUserQueue(order, sections, current = 0, anchor = 0, shuffleEnabled = true)
        assertEquals(listOf(0, 1, 4, 2, 3), plan.layout(5))
        assertEquals(listOf(3, 0, 1, 4, 2), plan.playback(5))
        assertEquals(0, plan.anchorIndex)
    }

    @Test
    fun `queueOrderFromPlayback takes the queue order from the shuffle order`() {
        val order = intArrayOf(0, 3, 1, 2)
        val sections = intArrayOf(n, q, n, q)
        val plan =
            planUserQueue(order, sections, current = 0, anchor = 0, shuffleEnabled = true, queueOrderFromPlayback = true)
        assertEquals(listOf(0, 3, 1, 2), plan.layout(4))
        assertEquals(listOf(0, 3, 1, 2), plan.playback(4))
    }

    @Test
    fun `reshuffle reorders only the context and keeps played queue items as history`() {
        val order = intArrayOf(0, 1, 2, 3, 4, 5)
        val sections = intArrayOf(p, n, n, q, n, n)
        var offered = emptyList<Int>()
        val plan =
            planUserQueue(order, sections, current = 2, anchor = 2, shuffleEnabled = true) { context ->
                offered = context
                context.reversed()
            }
        val layout = plan.layout(6)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), layout)
        assertEquals(listOf(0, 2, 3, 5, 4, 1), plan.playback(6))
        assertEquals(listOf(1, 4, 5), offered.map { layout[it] })
    }

    @Test
    fun `reshuffle runs only when the shuffle order is read so it can see the moved layout`() {
        var calls = 0
        val plan =
            planUserQueue(IntArray(4) { it }, intArrayOf(n, n, n, q), current = 0, anchor = 0, shuffleEnabled = true) {
                calls++
                it
            }
        assertEquals(listOf(3 to 1), plan.moves)
        assertEquals(0, calls)
        assertContentEquals(intArrayOf(0, 1, 2, 3), plan.shuffleOrder)
        assertEquals(1, calls)
    }

    @Test
    fun `reshuffle with consumeHistory treats freshly played queue items as history`() {
        val order = intArrayOf(1, 0, 2, 3)
        val sections = intArrayOf(n, q, n, n)
        val plan =
            planUserQueue(order, sections, current = 0, anchor = 0, shuffleEnabled = true, consumeHistory = true) { it }
        assertEquals(listOf(1), plan.markPlayed)
        assertContentEquals(intArrayOf(1, 0, 2, 3), plan.shuffleOrder)
    }
}
