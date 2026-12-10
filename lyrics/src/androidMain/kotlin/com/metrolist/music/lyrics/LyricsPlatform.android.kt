package com.metrolist.music.lyrics

import android.icu.text.Transliterator
import android.os.Build
import com.metrolist.music.core.PlatformContext
import com.mocharealm.accompanist.lyrics.phonetics.AndroidPackLoader
import com.mocharealm.accompanist.lyrics.phonetics.PackLoader

internal actual fun platformPackLoader(context: PlatformContext): PackLoader = AndroidPackLoader(context)

private val icuHangul: Transliterator? by lazy {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Transliterator.getInstance("Hangul-Latin; Latin-ASCII") else null
}

internal actual fun icuHangulToLatin(text: String): String? =
    icuHangul?.let { synchronized(it) { it.transliterate(text) } }

internal actual fun hasNonLatinLetters(text: String): Boolean {
    var index = 0
    while (index < text.length) {
        val codePoint = text.codePointAt(index)
        if (Character.isLetter(codePoint) &&
            Character.UnicodeScript.of(codePoint) != Character.UnicodeScript.LATIN
        ) return true
        index += Character.charCount(codePoint)
    }
    return false
}
