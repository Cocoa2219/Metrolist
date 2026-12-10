package com.metrolist.music.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CoreTest {
    @Test
    fun lruDropsLeastRecentlyUsed() {
        val cache = LruCache<String, Int>(2)
        cache["a"] = 1
        cache["b"] = 2
        cache["a"]
        cache["c"] = 3
        assertNull(cache["b"])
        assertEquals(1, cache["a"])
        assertEquals(3, cache.getOrPut("c") { 9 })
    }

    @Test
    fun formatsLikeStringFormat() {
        assertEquals("07", 7.padZero(2))
        assertEquals("03.50", 3.5.toFixed(2, 5))
        assertEquals("59.99", 59.994.toFixed(2, 5))
        assertEquals("12", 12.4.toFixed(0))
    }
}
