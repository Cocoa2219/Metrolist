package com.metrolist.music.utils

import com.metrolist.music.core.PlatformContext

internal actual fun PlatformContext.readAppFile(name: String): String? =
    filesDir.resolve(name).takeIf { it.exists() }?.readText()

internal actual fun PlatformContext.writeAppFile(name: String, text: String) = filesDir.resolve(name).writeText(text)

internal actual fun PlatformContext.deleteAppFile(name: String) {
    filesDir.resolve(name).delete()
}

internal actual fun PlatformContext.filesDirPath(): String = filesDir.absolutePath
