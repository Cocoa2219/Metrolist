package com.metrolist.music.core

import com.metrolist.music.extensions.matchesNormalizedQuery
import com.metrolist.music.extensions.normalizeForSearch
import com.metrolist.music.utils.makeTimeString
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

    @Test
    fun md5MatchesKnownVectors() {
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", md5Hex(""))
        assertEquals("900150983cd24fb0d6963f7d28e17f72", md5Hex("abc"))
    }

    @Test
    fun makeTimeStringMatchesTheOldFormat() {
        assertEquals("", makeTimeString(null))
        assertEquals("0:05", makeTimeString(5_000))
        assertEquals("1:02:03", makeTimeString(3_723_000))
        assertEquals("1:00:00:09", makeTimeString(86_409_000))
    }

    @Test
    fun searchNormalizationDropsAccentsAndCase() {
        assertEquals("beyonce", " Beyonc\u00e9 ".normalizeForSearch())
        assertEquals(true, matchesNormalizedQuery("sigur ros", "Sigur R\u00f3s"))
        assertEquals(false, matchesNormalizedQuery("abba", "Sigur R\u00f3s", null))
    }
}
