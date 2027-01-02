package com.metrolist.music.recognition

import com.metrolist.shazamkit.models.RecognitionResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class RecognitionHistoryMappingTest {
    @Test
    fun `copies every result field and leaves id and liked at their defaults`() {
        val history = RecognitionResult(
            trackId = "t1",
            title = "Title",
            artist = "Artist",
            album = "Album",
            coverArtUrl = "cover",
            coverArtHqUrl = "coverHq",
            genre = "Genre",
            releaseDate = "2020",
            label = "Label",
            lyrics = listOf("line"),
            shazamUrl = "shazam",
            appleMusicUrl = "apple",
            spotifyUrl = "spotify",
            isrc = "ISRC",
            youtubeVideoId = "yt",
        ).toRecognitionHistory()

        assertEquals(0L, history.id)
        assertEquals("t1", history.trackId)
        assertEquals("Title", history.title)
        assertEquals("Artist", history.artist)
        assertEquals("Album", history.album)
        assertEquals("cover", history.coverArtUrl)
        assertEquals("coverHq", history.coverArtHqUrl)
        assertEquals("Genre", history.genre)
        assertEquals("2020", history.releaseDate)
        assertEquals("Label", history.label)
        assertEquals("shazam", history.shazamUrl)
        assertEquals("apple", history.appleMusicUrl)
        assertEquals("spotify", history.spotifyUrl)
        assertEquals("ISRC", history.isrc)
        assertEquals("yt", history.youtubeVideoId)
        assertFalse(history.liked)
    }
}
