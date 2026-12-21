/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.music.db.MusicDatabase

class HistoryViewModel(
    context: Context,
    val database: MusicDatabase,
) : ViewModel() {
    private val holder = HistoryStateHolder(viewModelScope, context, database)

    val historySource = holder.historySource
    val historyPage = holder.historyPage
    val events = holder.events

    fun fetchRemoteHistory() = holder.fetchRemoteHistory()
}
