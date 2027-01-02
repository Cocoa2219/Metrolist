/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope

class ChartsViewModel() : ViewModel() {
    private val holder = ChartsStateHolder(viewModelScope)

    val chartsPage = holder.chartsPage
    val isLoading = holder.isLoading
    val error = holder.error

    fun loadCharts() = holder.loadCharts()

    fun loadMore() = holder.loadMore()
}
