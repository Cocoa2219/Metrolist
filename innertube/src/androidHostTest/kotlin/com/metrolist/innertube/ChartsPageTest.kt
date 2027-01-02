package com.metrolist.innertube

import com.metrolist.innertube.models.ArtistItem
import com.metrolist.innertube.models.PlaylistItem
import com.metrolist.innertube.models.response.BrowseResponse
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartsPageTest {
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    // A charts page as YouTube Music served it in December 2026: chart playlists, top artists and podcasts, no songs.
    @Test
    fun `keeps chart playlists and top artists, leaves podcasts out`() {
        val text = javaClass.classLoader!!.getResource("charts_browse.json")!!.readText()
        val page = YouTube.chartsPageOf(json.decodeFromString<BrowseResponse>(text))

        assertEquals(listOf("Video charts", "Genres", "Top artists"), page.sections.map { it.title })
        val videoCharts = page.sections[0].items
        assertTrue(videoCharts.all { it is PlaylistItem })
        assertTrue(videoCharts.none { it.id.startsWith("VL") })
        assertEquals("Top 100 Live Performances - United States", videoCharts.first().title)
        val artists = page.sections[2].items
        assertTrue(artists.all { it is ArtistItem })
        assertEquals("YoungBoy Never Broke Again", artists.first().title)
        assertEquals("UCR28YDxjDE3ogQROaNdnRbQ", artists.first().id)
    }
}
