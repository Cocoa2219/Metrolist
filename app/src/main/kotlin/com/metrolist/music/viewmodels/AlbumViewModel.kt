/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.music.db.MusicDatabase

class AlbumViewModel(
    database: MusicDatabase,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val holder = AlbumStateHolder(viewModelScope, database, savedStateHandle.get<String>("albumId")!!)

    val albumId = holder.albumId
    val playlistId = holder.playlistId
    val albumWithSongs = holder.albumWithSongs
    val otherVersions = holder.otherVersions
}
