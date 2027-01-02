/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.music.db.MusicDatabase

class ArtistAlbumsViewModel(
    database: MusicDatabase,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val holder = ArtistAlbumsStateHolder(viewModelScope, database, savedStateHandle.get<String>("artistId")!!)

    val artist = holder.artist
    val albums = holder.albums
}
