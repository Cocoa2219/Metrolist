/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import co.touchlab.kermit.Logger
import com.metrolist.music.constants.AccountChannelHandleKey
import com.metrolist.music.constants.AccountEmailKey
import com.metrolist.music.constants.AccountNameKey
import com.metrolist.music.constants.DataSyncIdKey
import com.metrolist.music.constants.InnerTubeAuthUserKey
import com.metrolist.music.constants.InnerTubeCookieKey
import com.metrolist.music.constants.VisitorDataKey
import com.metrolist.music.core.AppRestarter
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.ioDispatcher
import com.metrolist.music.utils.SyncUtils
import com.metrolist.music.utils.safeDataStoreEdit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * [forgetAccount] is the platform's full logout: the shared `logout` plus clearing the
 * web view cookies that would otherwise sign the user straight back in.
 */
class AccountSettingsStateHolder(
    private val scope: CoroutineScope,
    private val context: PlatformContext,
    private val syncUtils: SyncUtils,
    private val appRestarter: AppRestarter,
    private val forgetAccount: suspend () -> Unit,
) {
    /**
     * Clear all library data including songs, albums, artists, playlists, podcasts.
     */
    suspend fun clearAllLibraryData() {
        Logger.d("[LOGOUT_CLEAR] ViewModel: clearAllLibraryData called")
        syncUtils.clearAllLibraryData()
        Logger.d("[LOGOUT_CLEAR] ViewModel: clearAllLibraryData completed")
    }

    /**
     * Forget the account FIRST (clearing auth so all background syncs skip),
     * THEN clear all library data. This prevents sync operations that are
     * triggered by the database becoming empty from re-adding songs.
     */
    suspend fun logoutAndClearLibraryData() {
        Logger.d("[LOGOUT_CLEAR] ViewModel: logoutAndClearLibraryData called")
        withContext(ioDispatcher) {
            // Forget account first — clears cookie/auth from DataStore.
            // Once isLoggedIn() returns false, ALL sync operations will skip.
            forgetAccount()

            // Now clear the local database. Any sync coroutines that observe
            // the empty state will check isLoggedIn() and skip silently.
            syncUtils.clearAllLibraryData()
        }
        Logger.d("[LOGOUT_CLEAR] ViewModel: logoutAndClearLibraryData completed")
    }

    /**
     * Just logout without clearing library data
     */
    suspend fun logoutKeepData(onCookieChange: (String) -> Unit) {
        Logger.d("[LOGOUT_KEEP] ViewModel: logoutKeepData called")
        withContext(ioDispatcher) {
            forgetAccount()
        }
        Logger.d("[LOGOUT_KEEP] ViewModel: Account forgotten, clearing cookie in UI")
        onCookieChange("")
    }

    /**
     * Save token credentials atomically to DataStore, then restart the app.
     * This ensures all writes complete before the process is killed,
     * preventing the race condition where the restart kills the process
     * before async DataStore coroutines finish writing.
     */
    fun saveTokenAndRestart(
        cookie: String,
        visitorData: String,
        dataSyncId: String,
        authUser: String,
        accountName: String,
        accountEmail: String,
        accountChannelHandle: String,
    ) {
        scope.launch(ioDispatcher) {
            val saved = context.safeDataStoreEdit { settings ->
                settings[InnerTubeCookieKey] = cookie
                settings[VisitorDataKey] = visitorData
                settings[DataSyncIdKey] = dataSyncId
                settings[InnerTubeAuthUserKey] = authUser.filter(Char::isDigit).ifBlank { "0" }
                settings[AccountNameKey] = accountName
                settings[AccountEmailKey] = accountEmail
                settings[AccountChannelHandleKey] = accountChannelHandle
            }
            if (!saved) {
                Logger.e("saveTokenAndRestart: DataStore write failed — skipping restart to avoid losing credentials")
                return@launch
            }
            withContext(Dispatchers.Main) {
                appRestarter.restart()
            }
        }
    }
}
