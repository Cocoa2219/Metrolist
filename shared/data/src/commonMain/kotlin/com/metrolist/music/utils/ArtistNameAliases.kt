/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import com.metrolist.music.core.PlatformContext
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

object ArtistNameAliases {
    const val BACKUP_FILENAME = "artist_name_aliases.json"
    private const val PREFERENCES_NAME = "artist_name_aliases"

    private val _aliases = MutableStateFlow<Map<String, String>>(emptyMap())
    val aliases = _aliases.asStateFlow()

    private val lock = SynchronizedObject()

    @kotlin.concurrent.Volatile
    private var preferences: StringStore? = null

    fun initialize(context: PlatformContext) {
        if (preferences != null) return

        synchronized(lock) {
            if (preferences != null) return

            val store = StringStore(context, PREFERENCES_NAME)
            _aliases.value = store.all()
            preferences = store
        }
    }

    fun set(
        context: PlatformContext,
        artistId: String,
        channelId: String?,
        originalName: String,
        name: String,
    ) {
        initialize(context)
        val currentAliases = _aliases.value
        val aliasKeys =
            buildSet {
                add(artistId)
                channelId?.let(::add)
                add(nameKey(originalName))
                currentAliases.filterValues { it == originalName }.keys.forEach(::add)
            }
        preferences?.putAll(aliasKeys.associateWith { name })
        _aliases.update { aliases -> aliases + aliasKeys.associateWith { name } }
    }

    fun resolve(
        artistId: String?,
        fallback: String,
    ): String = resolve(_aliases.value, artistId, fallback)

    fun resolve(
        aliases: Map<String, String>,
        artistId: String?,
        fallback: String,
    ): String {
        var resolvedName = artistId?.let(aliases::get) ?: aliases[nameKey(fallback)] ?: fallback
        var nextName = aliases[nameKey(resolvedName)] ?: return resolvedName
        val visitedNames = mutableSetOf(resolvedName)
        while (visitedNames.add(nextName)) {
            resolvedName = nextName
            nextName = aliases[nameKey(resolvedName)] ?: return resolvedName
        }
        return resolvedName
    }

    fun serialize(): String = Json.encodeToString(_aliases.value)

    fun deserialize(serializedAliases: String): Map<String, String> = Json.decodeFromString(serializedAliases)

    fun restore(
        context: PlatformContext,
        restoredAliases: Map<String, String>,
    ) {
        initialize(context)
        preferences?.replaceAll(restoredAliases)
        _aliases.value = restoredAliases
    }

    private fun nameKey(name: String) = "name:$name"
}

/** A small persistent string map: SharedPreferences on Android, NSUserDefaults on iOS. */
internal expect class StringStore(context: PlatformContext, name: String) {
    fun all(): Map<String, String>

    fun putAll(values: Map<String, String>)

    fun remove(key: String)

    /** Replaces every entry and waits for the write. */
    fun replaceAll(values: Map<String, String>)
}
