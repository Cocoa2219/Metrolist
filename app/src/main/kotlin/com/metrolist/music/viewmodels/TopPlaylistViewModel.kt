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

class TopPlaylistViewModel(
    context: Context,
    database: MusicDatabase,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val holder = TopPlaylistStateHolder(viewModelScope, context, database, savedStateHandle.get<String>("top")!!)

    val top = holder.top
    val topPeriod = holder.topPeriod
    val topSongs = holder.topSongs
}
