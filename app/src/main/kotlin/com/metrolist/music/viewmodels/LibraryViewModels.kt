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
import com.metrolist.music.playback.DownloadUtil
import com.metrolist.music.utils.SyncUtils

class LibrarySongsViewModel(
    context: Context,
    database: MusicDatabase,
    downloadUtil: DownloadUtil,
    syncUtils: SyncUtils,
) : ViewModel() {
    private val holder = LibrarySongsStateHolder(viewModelScope, context, database, syncUtils)

    val searchQuery = holder.searchQuery
    val debouncedSearchQuery = holder.debouncedSearchQuery
    val allSongs = holder.allSongs

    fun updateSearchQuery(query: String) = holder.updateSearchQuery(query)

    fun syncLikedSongs() = holder.syncLikedSongs()

    fun syncLibrarySongs() = holder.syncLibrarySongs()

    fun syncUploadedSongs() = holder.syncUploadedSongs()
}

class LibraryArtistsViewModel(
    context: Context,
    database: MusicDatabase,
    syncUtils: SyncUtils,
) : ViewModel() {
    private val holder = LibraryArtistsStateHolder(viewModelScope, context, database, syncUtils)

    val searchQuery = holder.searchQuery
    val debouncedSearchQuery = holder.debouncedSearchQuery
    val allArtists = holder.allArtists
    val filteredArtists = holder.filteredArtists

    fun updateSearchQuery(query: String) = holder.updateSearchQuery(query)

    fun sync() = holder.sync()
}

class LibraryAlbumsViewModel(
    context: Context,
    database: MusicDatabase,
    syncUtils: SyncUtils,
) : ViewModel() {
    private val holder = LibraryAlbumsStateHolder(viewModelScope, context, database, syncUtils)

    val searchQuery = holder.searchQuery
    val debouncedSearchQuery = holder.debouncedSearchQuery
    val allAlbums = holder.allAlbums

    fun updateSearchQuery(query: String) = holder.updateSearchQuery(query)

    fun sync() = holder.sync()
}

class LibraryPlaylistsViewModel(
    context: Context,
    database: MusicDatabase,
    syncUtils: SyncUtils,
) : ViewModel() {
    private val holder = LibraryPlaylistsStateHolder(viewModelScope, context, database, syncUtils)

    val searchQuery = holder.searchQuery
    val debouncedSearchQuery = holder.debouncedSearchQuery
    val allPlaylists = holder.allPlaylists
    val topValue = holder.topValue

    fun updateSearchQuery(query: String) = holder.updateSearchQuery(query)

    fun sync() = holder.sync()
}

class ArtistSongsViewModel(
    context: Context,
    database: MusicDatabase,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val holder =
        ArtistSongsStateHolder(viewModelScope, context, database, savedStateHandle.get<String>("artistId")!!)

    val artist = holder.artist
    val songs = holder.songs
}

class LibraryMixViewModel(
    context: Context,
    database: MusicDatabase,
    syncUtils: SyncUtils,
) : ViewModel() {
    private val holder = LibraryMixStateHolder(viewModelScope, context, database, syncUtils)

    val isRefreshing = holder.isRefreshing
    val searchQuery = holder.searchQuery
    val debouncedSearchQuery = holder.debouncedSearchQuery
    val topValue = holder.topValue
    val artists = holder.artists
    val albums = holder.albums
    val songs = holder.songs
    val playlists = holder.playlists

    fun updateSearchQuery(query: String) = holder.updateSearchQuery(query)

    fun syncAllLibrary() = holder.syncAllLibrary()

    fun refresh() = holder.refresh()
}

class LibraryPodcastsViewModel(
    context: Context,
    database: MusicDatabase,
    syncUtils: SyncUtils,
) : ViewModel() {
    private val holder = LibraryPodcastsStateHolder(viewModelScope, context, database, syncUtils)

    val subscribedChannels = holder.subscribedChannels
    val sePlaylist = holder.sePlaylist
    val rdpnPlaylist = holder.rdpnPlaylist
    val podcastChannels = holder.podcastChannels
    val downloadedEpisodes = holder.downloadedEpisodes
    val savedEpisodes = holder.savedEpisodes

    fun clearPodcastData() = holder.clearPodcastData()

    suspend fun refreshAll() = holder.refreshAll()

    fun refreshChannels() = holder.refreshChannels()
}
