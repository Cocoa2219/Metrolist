/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.utils.SyncUtils

class AutoPlaylistViewModel(
    context: Context,
    database: MusicDatabase,
    savedStateHandle: SavedStateHandle,
    syncUtils: SyncUtils,
) : ViewModel() {
    private val holder =
        AutoPlaylistStateHolder(viewModelScope, context, database, syncUtils, savedStateHandle.get<String>("playlist")!!)

    val playlist = holder.playlist
    val isRefreshing = holder.isRefreshing
    val likedSongs = holder.likedSongs

    fun syncLikedSongs() = holder.syncLikedSongs()

    fun syncUploadedSongs() = holder.syncUploadedSongs()

    fun refresh() = holder.refresh()
}
