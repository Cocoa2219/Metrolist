package com.metrolist.innertube.pages

import com.metrolist.innertube.models.AlbumItem
import com.metrolist.innertube.models.MusicTwoRowItemRenderer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryPageTest {
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    private fun albumCard(overlay: String) =
        """
        {
          "title": {"runs": [{"text": "Saved Album"}]},
          "subtitle": {"runs": [{"text": "Album"}, {"text": " • "}, {"text": "Some Artist", "navigationEndpoint": {"browseEndpoint": {"browseId": "UCartist", "browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": "MUSIC_PAGE_TYPE_ARTIST"}}}}}, {"text": " • "}, {"text": "2024"}]},
          "thumbnailRenderer": {"musicThumbnailRenderer": {"thumbnail": {"thumbnails": [{"url": "https://example.com/a.jpg", "width": 226, "height": 226}]}}},
          "navigationEndpoint": {"browseEndpoint": {"browseId": "MPREb_saved", "browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": "MUSIC_PAGE_TYPE_ALBUM"}}}}
          $overlay
        }
        """.trimIndent()

    // A saved album whose card has no play button was dropped, so the sync never saved it (missing in Library > Albums).
    @Test
    fun `album card without a play button is kept`() {
        val album = LibraryPage.fromMusicTwoRowItemRenderer(json.decodeFromString<MusicTwoRowItemRenderer>(albumCard("")))
        album as AlbumItem
        assertEquals("MPREb_saved", album.browseId)
        assertEquals("", album.playlistId)
        assertEquals("Saved Album", album.title)
        assertEquals(2024, album.year)
    }

    @Test
    fun `album card with a play button keeps its playlist id`() {
        val overlay =
            """, "thumbnailOverlay": {"musicItemThumbnailOverlayRenderer": {"content": {"musicPlayButtonRenderer": {"playNavigationEndpoint": {"watchPlaylistEndpoint": {"playlistId": "OLAK5uy_saved"}}}}}}"""
        val album = LibraryPage.fromMusicTwoRowItemRenderer(json.decodeFromString<MusicTwoRowItemRenderer>(albumCard(overlay)))
        assertEquals("OLAK5uy_saved", (album as AlbumItem).playlistId)
    }
}
