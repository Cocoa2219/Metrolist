package com.metrolist.music.playback

import com.metrolist.music.db.entities.ArtistEntity
import com.metrolist.music.db.entities.Song
import com.metrolist.music.db.entities.SongEntity
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test


class VoiceSearchMatcherTest {
    private fun song(title: String, vararg artists: String): Song {
        val songEntity = SongEntity(
            id = title.replace(" ", "_").lowercase(),
            title = title,
            duration = 200,
            thumbnailUrl = null,
        )
        val artistEntities = artists.map { name ->
            ArtistEntity(id = name.lowercase(), name = name)
        }
        return Song(
            song = songEntity,
            artists = artistEntities,
            album = null,
        )
    }

    // Jaro-Winkler and Tokenization
    @Test
    fun `jaro-winkler and tokenizer edge cases`() {
        assertEquals(1.0, VoiceSearchMatcher.jaroWinkler("hello", "hello"), 0.0, "jw: identical strings")
        assertEquals(0.0, VoiceSearchMatcher.jaroWinkler("", "hello"), 0.0, "jw: empty vs non-empty")
        assertEquals(0.0, VoiceSearchMatcher.jaroWinkler("hello", ""), 0.0, "jw: non-empty vs empty")
        assertEquals(1.0, VoiceSearchMatcher.jaroWinkler("", ""), 0.0, "jw: both empty")
        assertTrue(VoiceSearchMatcher.jaroWinkler("martha", "marhta") > 0.9, "jw: similar strings")
        assertEquals(0.0, VoiceSearchMatcher.jaroWinkler("abc", "xyz"), 0.0, "jw: dissimilar strings")
        assertTrue(
            VoiceSearchMatcher.jaroWinkler("MARGHERITA", "MARMMELLATA") < 0.7,
            "jw: boost threshold blocks low jaro",
        )
        assertEquals(
            setOf("don", "t", "stop", "me", "now"),
            VoiceSearchMatcher.tokenize("Don't Stop Me Now!"),
            "tokenize: strips punctuation",
        )
    }

    // Ranking
    @Test
    fun `exact match scores 1 and is order-independent`() {
        val candidates = listOf(
            song("Bohemian Rhapsody", "Queen"),
            song("Bohemian Like You", "Dandy Warhols"),
        )
        val ranked = VoiceSearchMatcher.rankAll("Bohemian Rhapsody", candidates)
        assertEquals("Bohemian Rhapsody", ranked.first().song.title, "exact: best title")
        assertEquals(1.0, ranked.first().score, 0.0, "exact: best score")

        val reversed = VoiceSearchMatcher.rankAll(
            "Pressure Under",
            listOf(song("Under Pressure", "Queen")),
            )
        assertEquals(1.0, reversed.first().score, 0.0, "exact: reversed order score")
    }
    @Test
    fun `artist tokens are stripped before scoring`() {
        val single = VoiceSearchMatcher.rankAll(
            "The Weeknd Blinding Lights",
            listOf(
                song("Blinding Lights", "The Weeknd"),
                song("Lights", "Ellie Goulding"),
            ),
        )
        assertEquals("Blinding Lights", single.first().song.title, "artist-strip: best")
        assertEquals(0.95, single.first().score, 0.001, "artist-strip: score")

        val multi = VoiceSearchMatcher.rankAll(
            "Queen David Bowie Under Pressure",
            listOf(song("Under Pressure", "Queen", "David Bowie")),
        )
        assertEquals(0.95, multi.first().score, 0.001, "artist-strip multi: score")

        val artistOnly = VoiceSearchMatcher.rankAll(
            "Queen",
            listOf(
                song("Song A", "Queen"),
                song("Song B", "Beatles"),
            ),
        )
        assertEquals(0.5, artistOnly.first().score, 0.001, "artist-only: score")
    }
    @Test
    fun `fuzzy matching and generic-query guard`() {
        val fuzzyBlocked = VoiceSearchMatcher.rankAll("Go", listOf(song("Go Away", "A")))
        assertEquals(0.0, fuzzyBlocked.first().score, 0.0, "generic: fuzzy blocked")
        val exactGeneric = VoiceSearchMatcher.rankAll("Go", listOf(song("Go", "A")))
        assertEquals(1.0, exactGeneric.first().score, 0.0, "generic: exact still allowed")

        val typo = VoiceSearchMatcher.rankAll(
            "Bohemian Rapsody",
            listOf(song("Bohemian Rhapsody", "Queen")),
        )
        assertTrue(typo.first().score >= VoiceSearchMatcher.STRONG_MATCH_THRESHOLD, "fuzzy typo: above threshold")

        val punct = VoiceSearchMatcher.rankAll(
            "Dont Stop Me Now",
            listOf(song("Don't Stop Me Now!", "Some artist")),
        )
        assertTrue(punct.first().score >= VoiceSearchMatcher.STRONG_MATCH_THRESHOLD, "punctuation: above threshold")
    }
    @Test
    fun `edge cases - no match and empty inputs and best not first`() {
        assertNull(
            VoiceSearchMatcher.findBest(
                "Bohemian Rhapsody",
                listOf(song("Completely Different", "Nobody"))
            ),
            "no-match: findBest returns null",
        )

        assertTrue(VoiceSearchMatcher.rankAll("Hello", emptyList()).isEmpty(), "empty: no candidates")
        assertTrue(VoiceSearchMatcher.rankAll("", listOf(song("S", "A"))).isEmpty(), "empty: blank query")

        val best = VoiceSearchMatcher.findBest(
            "Bohemian Rhapsody",
            listOf(
                song("Unrelated Song", "Nobody"),
                song("Bohemian Rhapsody", "Queen"),
                song("Another Song", "Someone"),
            ),
        )
        assertEquals("Bohemian Rhapsody", best?.title, "not-first: correct winner")
    }
}