package com.metrolist.music.core

import java.util.Locale

actual fun systemLocale(): LocaleInfo = Locale.getDefault().toLocaleInfo()

actual fun localeForLanguageTag(languageTag: String): LocaleInfo = Locale.forLanguageTag(languageTag).toLocaleInfo()

private fun Locale.toLocaleInfo() = LocaleInfo(language, country, toLanguageTag())
