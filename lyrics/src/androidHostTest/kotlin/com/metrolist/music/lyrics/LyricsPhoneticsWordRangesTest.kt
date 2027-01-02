package com.metrolist.music.lyrics

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mocharealm.accompanist.lyrics.core.utils.PhoneticLanguageHint
import com.mocharealm.accompanist.lyrics.core.utils.PhoneticRequest
import com.mocharealm.accompanist.lyrics.core.utils.PhoneticTextRange
import com.mocharealm.accompanist.lyrics.phonetics.ArrayByteSource
import com.mocharealm.accompanist.lyrics.phonetics.data.JapaneseData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LyricsPhoneticsWordRangesTest {
    @Before
    fun setUp() {
        // Robolectric cannot memory-map packed assets, so the pack is read into memory.
        val context = ApplicationProvider.getApplicationContext<Context>()
        LyricsPhonetics.initialize({ name -> ArrayByteSource(context.assets.open(name).use { it.readBytes() }) }) { packs ->
            listOf(JapaneseData.japanese(packs))
        }
    }

    private fun words(text: String) =
        LyricsPhonetics.wordRanges(text, LyricsPhonetics.JAPANESE)?.map { text.substring(it) }

    @Test
    fun particlesAndInflectionsStayWithTheirWord() {
        assertEquals(listOf("僕の", "心の", "奥で", "描いた"), words("僕の心の奥で描いた"))
        assertEquals(
            listOf("それが", "これから", "話す", "陳腐な", "モノローグさ"),
            words("それがこれから話す陳腐なモノローグさ"),
        )
        assertEquals(listOf("今宵", "音楽は", "ずっと", "ずっと", "止まない"), words("今宵音楽はずっとずっと止まない"))
    }

    @Test
    fun punctuationStaysWithTheTextBeforeIt() {
        assertEquals(listOf("なんて、", "ありふれた", "話なんだ"), words("なんて、ありふれた話なんだ"))
    }

    @Test
    fun aSingleWordIsNotSplit() {
        assertNull(words("星"))
    }

    @Test
    fun partsRejoinIntoTheWholeText() {
        val text = "本当に大切なものは目に見えないみたいなんだ"
        assertEquals(text, words(text)!!.joinToString(""))
    }

    @Test
    fun aSyllableCuttingAWordIsReadWithTheNext() {
        val text = "躊躇った"
        val request = PhoneticRequest(
            text,
            listOf(PhoneticLanguageHint(PhoneticTextRange(0, text.length), LyricsPhonetics.JAPANESE)),
            listOf(PhoneticTextRange(0, 2), PhoneticTextRange(2, 4)),
        )
        val projections = LyricsPhonetics.resolve(request).projections
        assertEquals(listOf("tameratta", null), projections.map { it.phonetic })
        assertEquals(listOf(true, true), projections.map { it.aligned })
    }

    @Test
    fun aSyllableCutBeforeASmallTsuIsReadWithTheNext() {
        val text = "あった"
        val request = PhoneticRequest(
            text,
            listOf(PhoneticLanguageHint(PhoneticTextRange(0, text.length), LyricsPhonetics.JAPANESE)),
            text.indices.map { PhoneticTextRange(it, it + 1) },
        )
        assertEquals(listOf("atta", null, null), LyricsPhonetics.resolve(request).projections.map { it.phonetic })
    }
}
