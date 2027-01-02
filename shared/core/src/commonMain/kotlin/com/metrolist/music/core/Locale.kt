package com.metrolist.music.core

/** The parts of a locale the app reads: "zh", "TW" and "zh-TW"; `country` is empty when the locale has none. */
data class LocaleInfo(val language: String, val country: String, val languageTag: String)

expect fun systemLocale(): LocaleInfo

expect fun localeForLanguageTag(languageTag: String): LocaleInfo
