package com.metrolist.music.lyrics

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mocharealm.accompanist.lyrics.phonetics.ArrayByteSource
import com.mocharealm.accompanist.lyrics.phonetics.data.JapaneseData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LyricsPhoneticsFuriganaTest {
    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        LyricsPhonetics.initialize({ name -> ArrayByteSource(context.assets.open(name).use { it.readBytes() }) }) { packs ->
            listOf(JapaneseData.japanese(packs))
        }
    }

    private fun furigana(text: String) =
        LyricsPhonetics.furigana(text).map { "${text.substring(it.start, it.end)}=${it.reading}" }

    @Test
    fun readingsSitOverKanjiOnly() {
        assertEquals(listOf("君=きみ", "気=き"), furigana("きっと君はもう気づいていた"))
        assertEquals(listOf("僕=ぼく", "心=こころ", "奥=おく", "描=えが"), furigana("僕の心の奥で描いた"))
        assertEquals(listOf("話=はな", "陳腐=ちんぷ"), furigana("それがこれから話す陳腐なモノローグさ"))
        assertEquals(listOf("言=い", "言葉=ことば"), furigana("ずっと言えない言葉があった"))
    }

    @Test
    fun kanaOnlyLinesHaveNone() {
        assertTrue(LyricsPhonetics.furigana("きっと").isEmpty())
    }
}
