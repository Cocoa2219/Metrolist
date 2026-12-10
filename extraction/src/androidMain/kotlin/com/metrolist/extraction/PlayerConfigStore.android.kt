package com.metrolist.extraction

import android.content.Context

internal actual class PlayerConfigStore actual constructor(context: Context) {
    private val preferences =
        context.applicationContext.getSharedPreferences("innertubex_player_config", Context.MODE_PRIVATE)

    actual fun getString(key: String): String = preferences.getString(key, "").orEmpty()

    actual fun putString(key: String, value: String) = preferences.edit().putString(key, value).apply()

    actual fun getLong(key: String): Long = preferences.getLong(key, 0L)

    actual fun putLong(key: String, value: Long) = preferences.edit().putLong(key, value).apply()
}
