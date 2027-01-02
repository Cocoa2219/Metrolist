package com.metrolist.music.playback.queues

import com.metrolist.music.models.MediaMetadata
import kotlin.test.Test
import kotlin.test.assertEquals

class QueueStatusFilterTest {
    private fun item(id: String, explicit: Boolean = false) =
        MediaMetadata(id = id, title = id, artists = emptyList(), duration = 0, explicit = explicit)

    private val items = listOf(item("a", explicit = true), item("b"), item("c", explicit = true), item("d"))

    @Test
    fun `filtering keeps the selected song as the start item`() {
        val status = Queue.Status(null, items, mediaItemIndex = 3, position = 500L).filterExplicit()

        assertEquals(listOf("b", "d"), status.items.map { it.id })
        assertEquals("d", status.items[status.mediaItemIndex].id)
        assertEquals(500L, status.position)
    }

    @Test
    fun `filtered start song falls through to the next kept song`() {
        val status = Queue.Status(null, items, mediaItemIndex = 2, position = 500L).filterExplicit()

        assertEquals("d", status.items[status.mediaItemIndex].id)
        assertEquals(0L, status.position)
    }
}
