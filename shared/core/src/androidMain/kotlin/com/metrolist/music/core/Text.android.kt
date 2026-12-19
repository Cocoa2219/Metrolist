package com.metrolist.music.core

import java.text.Collator
import java.util.Locale

actual fun localeCollator(): Comparator<String> {
    val collator = Collator.getInstance(Locale.getDefault())
    collator.strength = Collator.PRIMARY
    return Comparator { a, b -> collator.compare(a, b) }
}

actual typealias JvmSerializable = java.io.Serializable

private val combiningMarks = "\\p{Mn}+".toRegex()

actual fun String.stripDiacritics(): String =
    java.text.Normalizer.normalize(this, java.text.Normalizer.Form.NFD).replace(combiningMarks, "")

actual fun languageDisplayName(languageTag: String): String = Locale.forLanguageTag(languageTag).displayLanguage
