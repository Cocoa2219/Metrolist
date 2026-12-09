// Added by Metrolist: readings drawn above the original text, such as furigana over kanji.
package com.mocharealm.accompanist.lyrics.ui.preparation

import androidx.compose.ui.text.TextLayoutResult
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeLine

/** [text] drawn above [start] until [end] of a line's joined syllable content. */
data class LyricsRuby(val start: Int, val end: Int, val text: String)

fun interface LyricsRubyProvider {
    fun ruby(line: KaraokeLine): List<LyricsRuby>
}

/** A measured reading at its position in line coordinates. */
class PreparedRuby internal constructor(val layout: TextLayoutResult, val x: Float, val y: Float)
