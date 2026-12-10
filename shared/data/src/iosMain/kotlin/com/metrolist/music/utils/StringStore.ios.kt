package com.metrolist.music.utils

import com.metrolist.music.core.PlatformContext
import platform.Foundation.NSUserDefaults

internal actual class StringStore actual constructor(context: PlatformContext, private val name: String) {
    private val defaults = NSUserDefaults.standardUserDefaults

    @Suppress("UNCHECKED_CAST")
    actual fun all(): Map<String, String> =
        (defaults.dictionaryForKey(name) as? Map<String, String>).orEmpty()

    actual fun putAll(values: Map<String, String>) = defaults.setObject(all() + values, forKey = name)

    actual fun remove(key: String) = defaults.setObject(all() - key, forKey = name)

    actual fun replaceAll(values: Map<String, String>) = defaults.setObject(values, forKey = name)
}
