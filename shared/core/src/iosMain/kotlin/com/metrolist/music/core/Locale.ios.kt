package com.metrolist.music.core

import platform.Foundation.NSLocale
import platform.Foundation.countryCode
import platform.Foundation.currentLocale
import platform.Foundation.languageCode
import platform.Foundation.scriptCode

actual fun systemLocale(): LocaleInfo = NSLocale.currentLocale.toLocaleInfo()

actual fun localeForLanguageTag(languageTag: String): LocaleInfo = NSLocale(localeIdentifier = languageTag).toLocaleInfo()

private fun NSLocale.toLocaleInfo() =
    LocaleInfo(
        language = languageCode,
        country = countryCode.orEmpty(),
        languageTag = listOfNotNull(languageCode, scriptCode, countryCode).joinToString("-"),
    )
