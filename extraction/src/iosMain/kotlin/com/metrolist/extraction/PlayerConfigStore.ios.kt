package com.metrolist.extraction

import com.metrolist.music.core.PlatformContext
import platform.Foundation.NSUserDefaults

internal actual class PlayerConfigStore actual constructor(context: PlatformContext) {
    private val defaults = NSUserDefaults(suiteName = "innertubex_player_config")

    actual fun getString(key: String): String = defaults.stringForKey(key).orEmpty()

    actual fun putString(key: String, value: String) = defaults.setObject(value, key)

    actual fun getLong(key: String): Long = defaults.integerForKey(key)

    actual fun putLong(key: String, value: Long) = defaults.setInteger(value, key)
}
