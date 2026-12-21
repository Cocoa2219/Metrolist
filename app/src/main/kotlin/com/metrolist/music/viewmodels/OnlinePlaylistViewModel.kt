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

class OnlinePlaylistViewModel(
    context: Context,
    savedStateHandle: SavedStateHandle,
    database: MusicDatabase,
) : ViewModel() {
    private val holder =
        OnlinePlaylistStateHolder(viewModelScope, context, database, savedStateHandle.get<String>("playlistId")!!)

    val isPodcastPlaylist = holder.isPodcastPlaylist
    val playlist = holder.playlist
    val playlistSongs = holder.playlistSongs
    val isLoading = holder.isLoading
    val error = holder.error
    val isLoadingMore = holder.isLoadingMore
    val dbPlaylist = holder.dbPlaylist
    val continuation get() = holder.continuation

    fun loadMoreSongs() = holder.loadMoreSongs()

    fun retry() = holder.retry()
}
