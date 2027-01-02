package com.metrolist.music.utils

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.appSupportDirectory
import okio.Path.Companion.toPath

private val settingsDataStore by lazy {
    PreferenceDataStoreFactory.createWithPath { "${appSupportDirectory()}/settings.preferences_pb".toPath() }
}

actual val PlatformContext.dataStore: DataStore<Preferences>
    get() = settingsDataStore

internal actual fun PlatformContext.ensureDataStoreDirectory() = Unit
