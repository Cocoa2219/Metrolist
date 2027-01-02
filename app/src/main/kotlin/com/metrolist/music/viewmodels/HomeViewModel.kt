/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.innertube.models.YTItem
import com.metrolist.innertube.pages.HomePage
import com.metrolist.music.constants.ShowWrappedCardKey
import com.metrolist.music.constants.WrappedSeenKey
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.ui.screens.wrapped.WrappedAudioService
import com.metrolist.music.ui.screens.wrapped.WrappedManager
import com.metrolist.music.utils.NetworkConnectivityObserver
import com.metrolist.music.utils.SyncUtils
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.reportException
import com.metrolist.music.utils.safeDataStoreEdit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate

class HomeViewModel(
    val context: Context,
    val database: MusicDatabase,
    val syncUtils: SyncUtils,
    val wrappedManager: WrappedManager,
    private val wrappedAudioService: WrappedAudioService,
    networkConnectivity: NetworkConnectivityObserver,
) : ViewModel() {
    private val holder = HomeStateHolder(viewModelScope, context, database, syncUtils, networkConnectivity)

    val isRefreshing = holder.isRefreshing
    val isLoading = holder.isLoading
    val isRandomizing = holder.isRandomizing

    val quickPicks = holder.quickPicks
    val dailyDiscover = holder.dailyDiscover
    val forgottenFavorites = holder.forgottenFavorites
    val keepListening = holder.keepListening
    val similarRecommendations = holder.similarRecommendations
    val accountPlaylists = holder.accountPlaylists
    val homePage = holder.homePage
    val explorePage = holder.explorePage
    val communityPlaylists = holder.communityPlaylists
    val selectedChip = holder.selectedChip

    val savedPodcastShows = holder.savedPodcastShows
    val episodesForLater = holder.episodesForLater

    val allLocalItems = holder.allLocalItems
    val allYtItems = holder.allYtItems

    val pinnedSpeedDialItems = holder.pinnedSpeedDialItems
    val speedDialItems = holder.speedDialItems

    suspend fun getRandomItem(): YTItem? = holder.getRandomItem()

    val accountName = holder.accountName
    val accountImageUrl = holder.accountImageUrl

    val showWrappedCard: StateFlow<Boolean> = context.dataStore.data.map { prefs ->
        val showWrappedPref = prefs[ShowWrappedCardKey] ?: false
        val seen = prefs[WrappedSeenKey] ?: false
        val isBeforeDate = LocalDate.now().isBefore(LocalDate.of(2026, 2, 1))

        isBeforeDate && (!seen || showWrappedPref)
    }.stateIn(viewModelScope, SharingStarted.Lazily, false)

    val wrappedSeen: StateFlow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[WrappedSeenKey] ?: false
    }.stateIn(viewModelScope, SharingStarted.Lazily, false)

    fun markWrappedAsSeen() {
        viewModelScope.launch(Dispatchers.IO) {
            context.safeDataStoreEdit {
                it[WrappedSeenKey] = true
            }
        }
    }

    fun loadMoreYouTubeItems(continuation: String?) = holder.loadMoreYouTubeItems(continuation)

    fun toggleChip(chip: HomePage.Chip?) = holder.toggleChip(chip)

    fun refresh() = holder.refresh()

    override fun onCleared() {
        super.onCleared()
        wrappedManager.dispose()
    }

    init {
        // Prepare wrapped data in background
        viewModelScope.launch(Dispatchers.IO) {
            showWrappedCard.collect { shouldShow ->
                if (shouldShow && !wrappedManager.state.value.isDataReady) {
                    try {
                        wrappedManager.prepare()
                        val state = wrappedManager.state.first { it.isDataReady }
                        val trackMap = state.trackMap
                        if (trackMap.isNotEmpty()) {
                            val firstTrackId = trackMap.entries.first().value
                            wrappedAudioService.prepareTrack(firstTrackId)
                        }
                    } catch (e: Exception) {
                        reportException(e)
                    }
                }
            }
        }
    }

    fun loadHomeData() = holder.loadHomeData()
}
