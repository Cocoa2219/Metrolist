package com.metrolist.innertube

import com.metrolist.innertube.models.PlaylistItem
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.response.BrowseResponse
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NewReleasesBrowseTest {
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    // FEmusic_new_releases as served in December 2026: an untitled grid with one featured playlist, then music videos.
    @Test
    fun `reads the featured release and the music videos`() {
        val text = javaClass.classLoader!!.getResource("new_releases_browse.json")!!.readText()
        val result = YouTube.browseResultOf(json.decodeFromString<BrowseResponse>(text))

        assertEquals(listOf(null, "Music videos"), result.items.map { it.title })
        val featured = result.items[0].items
        assertEquals(1, featured.size)
        assertTrue(featured.single() is PlaylistItem)
        assertEquals("RELEASED", featured.single().title)
        val videos = result.items[1].items
        assertTrue(videos.isNotEmpty())
        assertTrue(videos.filterIsInstance<SongItem>().isNotEmpty())
    }
}
