/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.utils.SyncUtils

class PlaylistsViewModel(
    context: Context,
    database: MusicDatabase,
    syncUtils: SyncUtils,
) : ViewModel() {
    private val holder = PlaylistsStateHolder(viewModelScope, context, database, syncUtils)

    val allPlaylists = holder.allPlaylists

    suspend fun sync() = holder.sync()
}
