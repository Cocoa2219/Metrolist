package com.metrolist.music.viewmodels

import com.metrolist.innertube.models.Artist
import com.metrolist.innertube.models.SongItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoverVersionsTest {
    private fun song(title: String, artist: String) =
        SongItem(id = "$title/$artist", title = title, artists = listOf(Artist(name = artist, id = null)), thumbnail = "")

    private val fixYou = song("Fix You", "Coldplay")

    @Test
    fun `a cover is told from a song with cover in its name`() {
        listOf(
            "Fix You (Coldplay Cover)", "Fix You - Coldplay (Cover by Jane)", "Fix You | covered by Jane", "[Cover] Fix You",
            "Coldplay - Fix You Acoustic Cover", "Fix You (Piano Cover Version)", "아이유 - 밤편지 커버", "Fix You (Cover Coldplay)", "밤편지 (COVER.제인)", "【歌ってみた】Lemon",
        ).forEach { assertTrue(isCover(it), it) }
        listOf("Cover Me Up", "Fix You", "Recover", "Undercover", "Discovery (Live)").forEach { assertFalse(isCover(it), it) }
    }

    @Test
    fun `the query names the original and not the cover artist`() {
        assertEquals("fix you coldplay", originalSongQuery("Fix You - Coldplay (Cover by Jane Doe)", listOf("Jane Doe")))
        assertEquals("fix you coldplay", originalSongQuery("Jane Doe - Fix You (Coldplay Cover) [Official Video]", listOf("Jane Doe")))
        assertEquals("coldplay fix you", originalSongQuery("Coldplay - Fix You Acoustic Cover", listOf("Jane Doe")))
        assertEquals("아이유 밤편지", originalSongQuery("아이유 - 밤편지 커버", listOf("제인")))
    }

    @Test
    fun `the original matches in title and artist before title alone`() {
        val results = listOf(song("Fix You (Cover)", "Coldplay"), song("Fix You", "Jane"), song("Fix You", "Other"), fixYou)
        assertEquals(fixYou, pickOriginal("Fix You - Coldplay (Cover by Jane)", listOf("Jane"), results))
        assertEquals("Other", pickOriginal("Fix You (Cover by Jane)", listOf("Jane"), results)?.artists?.first()?.name)
        val remix = song("Fix You (Remix)", "Coldplay")
        assertEquals(fixYou, pickOriginal("Coldplay - Fix You (cover)", listOf("Jane"), listOf(remix, fixYou)))
        // An unnamed artist's video may be one more cover.
        val video = song("Fix You", "Other").copy(musicVideoType = "MUSIC_VIDEO_TYPE_UGC")
        assertNull(pickOriginal("Fix You (Cover by Jane)", listOf("Jane"), listOf(video)))
        // One of the words is not the song.
        assertNull(pickOriginal("Run for Cover", listOf("Jane"), listOf(song("Run", "Other"))))
    }

    @Test
    fun `names in two scripts match by either`() {
        val original = song("밤편지 (Through the Night)", "IU (아이유)")
        assertEquals(original, pickOriginal("아이유 - 밤편지 커버", listOf("Jane"), listOf(original)))
        assertEquals(original, pickOriginal("IU - Through the Night (cover by Jane)", listOf("Jane"), listOf(original)))
    }

    @Test
    fun `versions are covers or the artist's own but not other songs or re-uploads`() {
        fun kind(title: String, artist: String) = versionKind(song(title, artist), "Fix You", listOf("Coldplay"))
        assertEquals(VersionKind.COVER, kind("Fix You (Coldplay cover)", "Jane"))
        assertEquals(VersionKind.COVER, kind("COLDPLAY - FIX YOU | JANE LIVE COVER #music", "Some Channel"))
        assertEquals(VersionKind.OTHER, kind("Fix You (Live in Buenos Aires)", "Coldplay"))
        assertEquals(VersionKind.OTHER, kind("Coldplay - Fix You (Live 2012)", "BBC"))
        assertNull(kind("Coldplay - Fix You (Lyrics)", "Some Channel"))
        assertNull(kind("Yellow (Coldplay cover)", "Jane"))
        assertNull(kind("Yellow", "Coldplay"))
    }
}
