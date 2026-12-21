/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope

class YouTubeBrowseViewModel(
    val context: Context,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val holder =
        YouTubeBrowseStateHolder(
            viewModelScope,
            context,
            savedStateHandle.get<String>("browseId")!!,
            savedStateHandle.get<String>("params"),
        )

    val result = holder.result
}
