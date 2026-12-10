package com.metrolist.music.utils

import androidx.datastore.core.DataStore
import androidx.datastore.core.IOException
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import co.touchlab.kermit.Logger
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.ioDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

expect val PlatformContext.dataStore: DataStore<Preferences>

internal expect fun PlatformContext.ensureDataStoreDirectory()

fun reportException(throwable: Throwable) {
    throwable.printStackTrace()
}

/**
 * Safe DataStore write that ensures the parent directory exists before every edit.
 * Catches and reports IOException instead of crashing the coroutine scope.
 * Returns true if the write succeeded, false if it failed.
 */
suspend fun PlatformContext.safeDataStoreEdit(
    transform: suspend (MutablePreferences) -> Unit,
): Boolean =
    try {
        ensureDataStoreDirectory()
        dataStore.edit(transform)
        true
    } catch (e: IOException) {
        Logger.e("DataStore edit failed", e)
        reportException(e)
        false
    }

operator fun <T> DataStore<Preferences>.get(key: Preferences.Key<T>): T? =
    runBlocking(ioDispatcher) {
        data.first()[key]
    }

fun <T> DataStore<Preferences>.get(
    key: Preferences.Key<T>,
    defaultValue: T,
): T =
    runBlocking(ioDispatcher) {
        data.first()[key] ?: defaultValue
    }
