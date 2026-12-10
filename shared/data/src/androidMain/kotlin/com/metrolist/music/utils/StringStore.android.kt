package com.metrolist.music.utils

import android.content.Context
import com.metrolist.music.core.PlatformContext

internal actual class StringStore actual constructor(context: PlatformContext, name: String) {
    private val preferences = context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)

    actual fun all(): Map<String, String> =
        preferences.all.mapNotNull { (key, value) ->
            (value as? String)?.let { key to it }
        }.toMap()

    actual fun putAll(values: Map<String, String>) {
        preferences.edit().apply {
            values.forEach { (key, value) -> putString(key, value) }
            apply()
        }
    }

    actual fun remove(key: String) = preferences.edit().remove(key).apply()

    actual fun replaceAll(values: Map<String, String>) {
        preferences.edit().apply {
            clear()
            values.forEach { (key, value) -> putString(key, value) }
            commit()
        }
    }
}
