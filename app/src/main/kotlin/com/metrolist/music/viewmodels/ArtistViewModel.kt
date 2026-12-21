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
import com.metrolist.music.utils.SyncUtils

class ArtistViewModel(
    context: Context,
    database: MusicDatabase,
    syncUtils: SyncUtils,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val holder =
        ArtistStateHolder(
            viewModelScope,
            context,
            database,
            syncUtils,
            savedStateHandle.get<String>("artistId")!!,
            savedStateHandle.get<Boolean>("isPodcastChannel") ?: false,
        )

    val artistId = holder.artistId
    val artistPage = holder.artistPage
    val libraryArtist = holder.libraryArtist
    val isChannelSubscribed = holder.isChannelSubscribed
    val librarySongs = holder.librarySongs
    val libraryAlbums = holder.libraryAlbums

    fun fetchArtistsFromYTM() = holder.fetchArtistsFromYTM()

    fun toggleChannelSubscription() = holder.toggleChannelSubscription()
}
