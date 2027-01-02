/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.music.App
import com.metrolist.music.utils.ProcessAppRestarter
import com.metrolist.music.utils.SyncUtils

class AccountSettingsViewModel(
    context: Context,
    syncUtils: SyncUtils,
) : ViewModel() {
    private val holder =
        AccountSettingsStateHolder(
            viewModelScope,
            context,
            syncUtils,
            ProcessAppRestarter(context),
            forgetAccount = { App.forgetAccount(context) },
        )

    suspend fun clearAllLibraryData() = holder.clearAllLibraryData()

    suspend fun logoutAndClearLibraryData() = holder.logoutAndClearLibraryData()

    suspend fun logoutKeepData(onCookieChange: (String) -> Unit) = holder.logoutKeepData(onCookieChange)

    fun saveTokenAndRestart(
        cookie: String,
        visitorData: String,
        dataSyncId: String,
        authUser: String,
        accountName: String,
        accountEmail: String,
        accountChannelHandle: String,
    ) = holder.saveTokenAndRestart(
        cookie,
        visitorData,
        dataSyncId,
        authUser,
        accountName,
        accountEmail,
        accountChannelHandle,
    )
}
