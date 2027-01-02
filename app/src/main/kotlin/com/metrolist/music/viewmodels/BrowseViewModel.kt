/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope

class BrowseViewModel(
    savedStateHandle: SavedStateHandle
) : ViewModel() {
    private val holder = BrowseStateHolder(viewModelScope, savedStateHandle.get<String>("browseId"))

    val items = holder.items
    val title = holder.title
}
