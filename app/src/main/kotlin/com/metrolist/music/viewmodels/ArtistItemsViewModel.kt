/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope

class ArtistItemsViewModel(
    val context: Context,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val holder =
        ArtistItemsStateHolder(
            viewModelScope,
            context,
            savedStateHandle.get<String>("browseId")!!,
            savedStateHandle.get<String>("params"),
        )

    val title = holder.title
    val itemsPage = holder.itemsPage

    fun loadMore() = holder.loadMore()
}
