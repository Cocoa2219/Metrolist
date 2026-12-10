package com.metrolist.music.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSUserDomainMask

actual abstract class PlatformContext private constructor() {
    companion object {
        val INSTANCE: PlatformContext = object : PlatformContext() {}
    }
}

actual val ioDispatcher: CoroutineDispatcher get() = Dispatchers.IO

/** Application Support directory, created on first use. */
fun appSupportDirectory(): String =
    requireNotNull(
        NSFileManager.defaultManager.URLForDirectory(
            directory = NSApplicationSupportDirectory,
            inDomain = NSUserDomainMask,
            appropriateForURL = null,
            create = true,
            error = null,
        )?.path,
    ) { "No Application Support directory" }
