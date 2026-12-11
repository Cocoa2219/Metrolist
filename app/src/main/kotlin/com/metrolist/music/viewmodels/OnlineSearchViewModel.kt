/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.music.utils.SearchRoutes

class OnlineSearchViewModel(
    val context: Context,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val holder =
        OnlineSearchStateHolder(
            viewModelScope,
            context,
            SearchRoutes.decodeQuery(savedStateHandle.get<String>("query").orEmpty()),
        )

    val query = holder.query
    val filter = holder.filter
    val summaryPage = holder.summaryPage
    val viewStateMap = holder.viewStateMap

    fun loadMore() = holder.loadMore()
}
