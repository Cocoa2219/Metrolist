package com.metrolist.music.playback

import kotlin.test.Test
import kotlin.test.assertEquals

class SongCacheEvictionTest {
    private val files =
        listOf(
            CachedSongFile("new", bytes = 4, lastUsed = 3.0),
            CachedSongFile("old", bytes = 4, lastUsed = 1.0),
            CachedSongFile("middle", bytes = 4, lastUsed = 2.0),
        )

    @Test
    fun `a cache within its limit keeps everything`() {
        assertEquals(emptyList(), songCacheEvictions(files, maxBytes = 12))
    }

    @Test
    fun `the files used longest ago go until the rest fits`() {
        assertEquals(listOf("old"), songCacheEvictions(files, maxBytes = 11))
        assertEquals(listOf("old", "middle"), songCacheEvictions(files, maxBytes = 4))
    }

    @Test
    fun `a limit below the newest file empties the cache`() {
        assertEquals(listOf("old", "middle", "new"), songCacheEvictions(files, maxBytes = 3))
    }
}
