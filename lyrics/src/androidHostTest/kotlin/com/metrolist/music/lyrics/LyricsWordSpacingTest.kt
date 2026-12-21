package com.metrolist.music.lyrics

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Word timings on their own line take their spaces from the line's text, not one after every word. */
@RunWith(RobolectricTestRunner::class)
class LyricsWordSpacingTest {
    private fun spaces(lyrics: String) =
        LyricsUtils.parseLyrics(lyrics).first().words!!.map { it.hasTrailingSpace }

    @Test
    fun japaneseSungACharacterAtATimeHasNoSpaces() {
        assertEquals(listOf(false, false, false), spaces("[00:01.00]何を言\n<何:1.0:1.2|を:1.2:1.4|言:1.4:1.6>"))
    }

    @Test
    fun wordsKeepTheSpacesBetweenThem() {
        assertEquals(listOf(false, true, false), spaces("[00:01.00]Hello world\n<Hel:1.0:1.2|lo:1.2:1.4|world:1.4:1.6>"))
    }
}
