package com.metrolist.music.utils

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import java.io.File

@Volatile private var dataStoreInstance: DataStore<Preferences>? = null
private val dataStoreLock = Any()
private val Context.settingsDataStore by preferencesDataStore(name = "settings")

actual val Context.dataStore: DataStore<Preferences>
    get() {
        dataStoreInstance?.let { return it }
        synchronized(dataStoreLock) {
            dataStoreInstance?.let { return it }
            ensureDataStoreDirectory()
            return applicationContext.settingsDataStore.also { dataStoreInstance = it }
        }
    }

// On Samsung One UI 8.5+/Android 16 the directory can be missing after deep sleep,
// causing IOException in FileStorageConnection.writeScope() that crashes the process
// and triggers a soft reboot.
internal actual fun Context.ensureDataStoreDirectory() {
    File(filesDir, "datastore").mkdirs()
}
