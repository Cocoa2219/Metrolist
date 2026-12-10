package com.metrolist.music.core

/** Orders text the way the device's language does, ignoring case and accents. */
expect fun localeCollator(): Comparator<String>

/** `java.io.Serializable` on Android, so shared models keep working with Bundles and object streams. */
expect interface JvmSerializable

/** Removes accents and other combining marks: "é" becomes "e". */
expect fun String.stripDiacritics(): String

/** The language's name in the device's language ("ja" gives "Japanese"), or an empty string if unknown. */
expect fun languageDisplayName(languageTag: String): String
