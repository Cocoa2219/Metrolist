package com.metrolist.music.viewmodels

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.utils.SyncUtils

class OnlinePodcastViewModel(
    savedStateHandle: SavedStateHandle,
    val database: MusicDatabase,
    syncUtils: SyncUtils,
) : ViewModel() {
    private val holder =
        OnlinePodcastStateHolder(viewModelScope, database, syncUtils, savedStateHandle.get<String>("podcastId")!!)

    val podcast = holder.podcast
    val episodes = holder.episodes
    val libraryPodcast = holder.libraryPodcast
    val isLoading = holder.isLoading
    val error = holder.error

    fun toggleSubscription() = holder.toggleSubscription()

    fun toggleLibrary() = holder.toggleLibrary()

    fun retry() = holder.retry()
}
