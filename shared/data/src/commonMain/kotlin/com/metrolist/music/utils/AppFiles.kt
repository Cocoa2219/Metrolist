package com.metrolist.music.utils

import com.metrolist.music.core.PlatformContext

// Small text files in the app's private files directory: Context.filesDir on Android, Application Support on iOS.

/** Null when the file does not exist. */
internal expect fun PlatformContext.readAppFile(name: String): String?

internal expect fun PlatformContext.writeAppFile(name: String, text: String)

internal expect fun PlatformContext.deleteAppFile(name: String)

/** Absolute path of that directory. */
internal expect fun PlatformContext.filesDirPath(): String
