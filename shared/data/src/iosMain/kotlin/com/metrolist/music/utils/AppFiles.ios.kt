package com.metrolist.music.utils

import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.appSupportDirectory
import okio.FileSystem
import okio.Path.Companion.toPath

private fun appFile(name: String) = "${appSupportDirectory()}/$name".toPath()

internal actual fun PlatformContext.readAppFile(name: String): String? =
    appFile(name).takeIf(FileSystem.SYSTEM::exists)?.let { path -> FileSystem.SYSTEM.read(path) { readUtf8() } }

internal actual fun PlatformContext.writeAppFile(name: String, text: String) =
    FileSystem.SYSTEM.write(appFile(name)) { writeUtf8(text) }.let {}

internal actual fun PlatformContext.deleteAppFile(name: String) = FileSystem.SYSTEM.delete(appFile(name))

internal actual fun PlatformContext.filesDirPath(): String = appSupportDirectory()
