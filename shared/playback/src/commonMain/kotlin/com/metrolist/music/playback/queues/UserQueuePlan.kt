/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queues

/**
 * Songs added with "Play next" / "Add to queue" form a user queue that always plays right after the
 * current song, ahead of the rest of the playing context.
 */
object QueueSection {
    const val NONE = 0
    const val QUEUED = 1
    const val PLAYED = 2
}

/**
 * Steps that restore the layout `[history] [anchor] [user queue] [context]`, to be applied in this
 * order: [markPlayed], then [moves] one by one, then [shuffleOrder].
 *
 * @property markPlayed indices (before any move) whose section becomes [QueueSection.PLAYED].
 * @property moves sequential `from to` moves; each pair is expressed in the layout left by the previous one.
 * @property shuffleOrder playback order to install, in indices after the moves; null leaves it alone.
 *   Computed on first read, which must come after the moves are applied: the reshuffle callback may
 *   look items up by their moved index.
 * @property anchorIndex index of the anchor after the moves.
 */
class UserQueuePlan(
    val markPlayed: List<Int>,
    val moves: List<Pair<Int, Int>>,
    val anchorIndex: Int,
    computeShuffleOrder: (() -> IntArray)? = null,
) {
    val shuffleOrder: IntArray? by lazy(LazyThreadSafetyMode.NONE) { computeShuffleOrder?.invoke() }
}

/**
 * Plans the rearrangement that puts user-queued items physically right after the anchor. With shuffle
 * on, the playback order is rebuilt so they also play next while history and the remaining context keep
 * their order, or the context is reordered by [reshuffle] when given.
 *
 * @param order item indices in playback order.
 * @param sections [QueueSection] of every item, by index.
 * @param current index of the current item, -1 when there is none.
 * @param anchor item the user queue should follow, normally [current].
 * @param consumeHistory mark user-queued items already behind the current item as played.
 * @param queueOrderFromPlayback take the user queue order from [order] instead of the physical order.
 * @param reshuffle receives the context indices still to play and returns them in their new order.
 *   History is then reduced to items played from the user queue, so they don't come back.
 */
fun planUserQueue(
    order: IntArray,
    sections: IntArray,
    current: Int,
    anchor: Int,
    shuffleEnabled: Boolean,
    consumeHistory: Boolean = false,
    queueOrderFromPlayback: Boolean = false,
    reshuffle: ((List<Int>) -> List<Int>)? = null,
): UserQueuePlan {
    val count = sections.size
    val unchanged = UserQueuePlan(emptyList(), emptyList(), anchor)
    if (anchor < 0 || anchor >= count || current < 0) return unchanged
    val anchorPos = order.indexOf(anchor)
    if (anchorPos < 0) return unchanged

    val section = sections.copyOf()
    val markPlayed = ArrayList<Int>()
    if (consumeHistory) {
        for (pos in 0 until order.indexOf(current)) {
            if (section[order[pos]] == QueueSection.QUEUED) {
                section[order[pos]] = QueueSection.PLAYED
                markPlayed += order[pos]
            }
        }
    }

    val queued =
        (if (queueOrderFromPlayback) order.asList() else (0 until count).toList())
            .filter { it != anchor && it != current && section[it] == QueueSection.QUEUED }

    // Simulate the moves so that indices captured before them can still be resolved afterwards.
    val physical = MutableList(count) { it }
    val moves = ArrayList<Pair<Int, Int>>()
    queued.forEachIndexed { i, original ->
        val from = physical.indexOf(original)
        val anchorAt = physical.indexOf(anchor)
        val to = (if (from < anchorAt) anchorAt - 1 else anchorAt) + 1 + i
        if (from != to) {
            moves += from to to
            physical.add(to, physical.removeAt(from))
        }
    }
    val newIndexOf = IntArray(count)
    physical.forEachIndexed { index, original -> newIndexOf[original] = index }

    if (!shuffleEnabled) return UserQueuePlan(markPlayed, moves, newIndexOf[anchor])

    return UserQueuePlan(markPlayed, moves, newIndexOf[anchor]) {
        val queuedSet = queued.toHashSet()
        val desired = ArrayList<Int>(count)
        if (reshuffle == null) {
            val history = order.take(anchorPos).filter { it !in queuedSet }
            val context = order.drop(anchorPos + 1).filter { it !in queuedSet }
            (history + anchor + queued + context).mapTo(desired) { newIndexOf[it] }
        } else {
            val (played, context) =
                physical.indices
                    .filter { physical[it] != anchor && physical[it] !in queuedSet }
                    .partition { section[physical[it]] == QueueSection.PLAYED }
            desired += played
            desired += newIndexOf[anchor]
            queued.mapTo(desired) { newIndexOf[it] }
            desired += reshuffle(context)
        }
        desired.toIntArray()
    }
}
