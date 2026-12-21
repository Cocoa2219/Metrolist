package com.metrolist.music.core

import platform.Foundation.NSCaseInsensitiveSearch
import platform.Foundation.NSDiacriticInsensitiveSearch
import platform.Foundation.NSLocale
import platform.Foundation.NSMakeRange
import platform.Foundation.NSString
import platform.Foundation.NSWidthInsensitiveSearch
import platform.Foundation.compare
import platform.Foundation.currentLocale
import platform.Foundation.decomposedStringWithCanonicalMapping
import platform.Foundation.languageCode
import platform.Foundation.localizedStringForLanguageCode

@Suppress("CAST_NEVER_SUCCEEDS")
actual fun localeCollator(): Comparator<String> {
    val locale = NSLocale.currentLocale
    val options = NSCaseInsensitiveSearch or NSDiacriticInsensitiveSearch or NSWidthInsensitiveSearch
    return Comparator { a, b ->
        (a as NSString).compare(b, options, NSMakeRange(0u, a.length.toULong()), locale).toInt()
    }
}

actual interface JvmSerializable

@Suppress("CAST_NEVER_SUCCEEDS")
actual fun String.stripDiacritics(): String =
    (this as NSString).decomposedStringWithCanonicalMapping.filter { it.category != CharCategory.NON_SPACING_MARK }

actual fun languageDisplayName(languageTag: String): String =
    NSLocale.currentLocale.localizedStringForLanguageCode(NSLocale(localeIdentifier = languageTag).languageCode).orEmpty()
