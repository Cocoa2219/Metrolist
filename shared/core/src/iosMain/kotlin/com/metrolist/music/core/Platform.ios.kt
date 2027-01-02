package com.metrolist.music.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSBundle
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

/**
 * The app's string for [key], a name from the Android string resources, with [args] in place of
 * its `%@` and `%1$@` placeholders.
 */
fun localizedString(key: String, vararg args: String): String {
    var next = 0
    // One pass, so a placeholder inside an argument stays as it is.
    return placeholder.replace(NSBundle.mainBundle.localizedStringForKey(key, value = null, table = null)) { match ->
        val index = match.groupValues[1].toIntOrNull()?.minus(1) ?: next++
        args.getOrNull(index) ?: match.value
    }
}

private val placeholder = Regex("""%(?:(\d+)\$)?@""")
