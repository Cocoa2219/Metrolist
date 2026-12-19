/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import co.touchlab.kermit.Logger
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.AlbumItem
import com.metrolist.innertube.models.EpisodeItem
import com.metrolist.innertube.models.PlaylistItem
import com.metrolist.innertube.models.PodcastItem
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.filterExplicit
import com.metrolist.innertube.models.filterVideoSongs
import com.metrolist.innertube.models.filterYoutubeShorts
import com.metrolist.innertube.pages.ArtistPage
import com.metrolist.music.constants.HideExplicitKey
import com.metrolist.music.constants.HideVideoSongsKey
import com.metrolist.music.constants.HideYoutubeShortsKey
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.ioDispatcher
import com.metrolist.music.core.nowLocalDateTime
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.ArtistEntity
import com.metrolist.music.db.entities.deserializeArtistPage
import com.metrolist.music.db.entities.serializeArtistPage
import com.metrolist.music.db.entities.toArtistPage
import com.metrolist.music.extensions.filterExplicit
import com.metrolist.music.extensions.filterExplicitAlbums
import com.metrolist.music.utils.ArtistNameAliases
import com.metrolist.music.utils.SyncUtils
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.get
import com.metrolist.music.utils.reportException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.metrolist.music.extensions.filterVideoSongs as filterVideoSongsLocal

@OptIn(ExperimentalCoroutinesApi::class)
class ArtistStateHolder(
    private val scope: CoroutineScope,
    private val context: PlatformContext,
    private val database: MusicDatabase,
    private val syncUtils: SyncUtils,
    val artistId: String,
    private val isPodcastChannel: Boolean,
) {
    val artistPage = MutableStateFlow<ArtistPage?>(null)

    /** The failure of the last fetch; a cached page, if any, is still shown. */
    val error = MutableStateFlow<Throwable?>(null)

    // Track API subscription state separately
    private val _apiSubscribed = MutableStateFlow<Boolean?>(null)

    val libraryArtist = database.artist(artistId)
        .stateIn(scope, SharingStarted.Lazily, null)

    // Combine API state with local database state - local takes precedence when not logged in
    val isChannelSubscribed = kotlinx.coroutines.flow.combine(
        _apiSubscribed,
        database.artist(artistId),
    ) { apiState, localArtist ->
        val locallyBookmarked = localArtist?.artist?.bookmarkedAt != null
        locallyBookmarked || (apiState == true)
    }.stateIn(scope, SharingStarted.Eagerly, false)
    val librarySongs = context.dataStore.data
        .map { (it[HideExplicitKey] ?: false) to (it[HideVideoSongsKey] ?: false) }
        .distinctUntilChanged()
        .flatMapLatest { (hideExplicit, hideVideoSongs) ->
            database.artistSongsPreview(artistId).map { it.filterExplicit(hideExplicit).filterVideoSongsLocal(hideVideoSongs) }
        }
        .stateIn(scope, SharingStarted.Lazily, emptyList())
    val libraryAlbums = context.dataStore.data
        .map { it[HideExplicitKey] ?: false }
        .distinctUntilChanged()
        .flatMapLatest { hideExplicit ->
            database.artistAlbumsPreview(artistId).map { it.filterExplicitAlbums(hideExplicit) }
        }
        .stateIn(scope, SharingStarted.Lazily, emptyList())

    init {
        scope.launch {
            // Load cached page first for instant display, then fetch fresh data
            loadCachedPage()

            context.dataStore.data
                .map {
                    Triple(
                        it[HideExplicitKey] ?: false,
                        it[HideVideoSongsKey] ?: false,
                        it[HideYoutubeShortsKey] ?: false
                    )
                }
                .distinctUntilChanged()
                .collect {
                    fetchArtistsFromYTM()
                }
        }
    }

    private suspend fun loadCachedPage() {
        try {
            val cachedJson = database.artist(artistId).firstOrNull()?.artist?.cachedPageJson
            if (cachedJson != null) {
                val cachedDto = withContext(ioDispatcher) { deserializeArtistPage(cachedJson) }
                val page = cachedDto.toArtistPage()
                val hideExplicit = context.dataStore.get(HideExplicitKey, false)
                val hideVideoSongs = context.dataStore.get(HideVideoSongsKey, false)
                val hideYoutubeShorts = context.dataStore.get(HideYoutubeShortsKey, false)

                val filteredSections = page.sections
                    .map { section ->
                        section.copy(items = section.items.filterExplicit(hideExplicit).filterVideoSongs(hideVideoSongs).filterYoutubeShorts(hideYoutubeShorts))
                    }
                    .filter { section -> section.items.isNotEmpty() }

                artistPage.value = page.copy(sections = filteredSections)
                _apiSubscribed.value = page.isSubscribed
            }
        } catch (e: Exception) {
            reportException(e)
        }
    }

    fun fetchArtistsFromYTM() {
        scope.launch {
            val hideExplicit = context.dataStore.get(HideExplicitKey, false)
            val hideVideoSongs = context.dataStore.get(HideVideoSongsKey, false)
            val hideYoutubeShorts = context.dataStore.get(HideYoutubeShortsKey, false)
            YouTube.artist(artistId)
                .onSuccess { page ->
                    error.value = null
                    // Collect all items from all sections and resolve artist IDs once
                    val allItems = page.sections.flatMap { it.items }
                    val resolvedIdMap = if (allItems.isNotEmpty()) {
                        YouTube.resolveArtistIdMap(allItems)
                    } else {
                        emptyMap()
                    }

                    fun com.metrolist.innertube.models.Artist.resolve() =
                        if (id == null) resolvedIdMap[name]?.let { copy(id = it) } ?: this else this

                    // Resolve artist IDs and fetch durations from more endpoint
                    val resolvedSections = page.sections.map { section ->
                        section.copy(items = section.items.map { item ->
                            when (item) {
                                is SongItem -> item.copy(artists = item.artists.map { it.resolve() })
                                is AlbumItem -> item.copy(artists = item.artists?.map { it.resolve() })
                                is PlaylistItem -> item.copy(author = item.author?.resolve())
                                is EpisodeItem -> item.copy(author = item.author?.resolve())
                                is PodcastItem -> item.copy(author = item.author?.resolve())
                                else -> item
                            }
                        })
                    }

                    // Fetch song durations from the more endpoint if the first section has songs without duration
                    var sectionsWithDurations = resolvedSections
                    if (resolvedSections.isNotEmpty()) {
                        val needDurations = resolvedSections.first().items.any {
                            it is SongItem && it.duration == null
                        }
                        if (needDurations) {
                            val moreEndpoint = resolvedSections.first().moreEndpoint
                            if (moreEndpoint != null) {
                                try {
                                    val moreResult = withContext(ioDispatcher) {
                                        YouTube.artistItems(moreEndpoint)
                                    }
                                    moreResult
                                        .onSuccess { moreItems ->
                                            val durationById = moreItems.items.filterIsInstance<SongItem>()
                                                .associate { it.id to it.duration }
                                            if (durationById.isNotEmpty()) {
                                                sectionsWithDurations = listOf(resolvedSections.first().copy(
                                                    items = resolvedSections.first().items.map { item ->
                                                        if (item is SongItem && item.duration == null) {
                                                            item.copy(duration = durationById[item.id] ?: item.duration)
                                                        } else item
                                                    }
                                                )) + resolvedSections.drop(1)
                                            }
                                        }
                                        .onFailure { e -> reportException(e) }
                                } catch (e: Exception) {
                                    reportException(e)
                                }
                            }
                        }
                    }

                    val resolvedPage = page.copy(sections = sectionsWithDurations)
                    val filteredSections = resolvedPage.sections
                        .map { section ->
                            section.copy(items = section.items.filterExplicit(hideExplicit).filterVideoSongs(hideVideoSongs).filterYoutubeShorts(hideYoutubeShorts))
                        }
                        .filter { section -> section.items.isNotEmpty() }

                    artistPage.value = resolvedPage.copy(sections = filteredSections)
                    // Cache page data + persist artist metadata
                    scope.launch(ioDispatcher) {
                        try {
                            val cachedJson = serializeArtistPage(
                                sections = resolvedPage.sections,
                                description = resolvedPage.description,
                                subscriberCountText = resolvedPage.subscriberCountText,
                                monthlyListenerCount = resolvedPage.monthlyListenerCount,
                                isSubscribed = resolvedPage.isSubscribed,
                                artist = resolvedPage.artist,
                            )
                            val existingArtist = database.artist(artistId).firstOrNull()?.artist
                            if (existingArtist != null) {
                                database.update(
                                    existingArtist.copy(
                                        name = ArtistNameAliases.resolve(existingArtist.id, resolvedPage.artist.title),
                                        channelId = resolvedPage.artist.channelId ?: existingArtist.channelId,
                                        thumbnailUrl = resolvedPage.artist.thumbnail ?: existingArtist.thumbnailUrl,
                                        cachedPageJson = cachedJson,
                                        lastUpdateTime = nowLocalDateTime(),
                                    )
                                )
                            } else {
                                val apiArtist = resolvedPage.artist
                                database.insert(
                                    ArtistEntity(
                                        id = artistId,
                                        name = ArtistNameAliases.resolve(artistId, apiArtist.title),
                                        channelId = apiArtist.channelId,
                                        thumbnailUrl = apiArtist.thumbnail,
                                        cachedPageJson = cachedJson,
                                    )
                                )
                            }
                        } catch (e: Exception) {
                            reportException(e)
                        }
                    }
                    // Store API subscription state
                    _apiSubscribed.value = resolvedPage.isSubscribed
                }.onFailure {
                    error.value = it
                    reportException(it)
                }
        }
    }

    fun toggleChannelSubscription() {
        val channelId = artistPage.value?.artist?.channelId ?: artistId
        val isCurrentlySubscribed = isChannelSubscribed.value
        val shouldBeSubscribed = !isCurrentlySubscribed

        Logger.d { "[CHANNEL_TOGGLE] toggleChannelSubscription called: artistId=$artistId, channelId=$channelId, isCurrentlySubscribed=$isCurrentlySubscribed, shouldBeSubscribed=$shouldBeSubscribed" }

        // Optimistically update API state for immediate UI feedback
        _apiSubscribed.value = shouldBeSubscribed

        scope.launch(ioDispatcher) {
            Logger.d { "[CHANNEL_TOGGLE] Inside coroutine, updating database..." }
            // Update local database first (optimistic update)
            // Call DAO methods directly - they're synchronous on IO dispatcher
            val artist = libraryArtist.value?.artist
            Logger.d { "[CHANNEL_TOGGLE] libraryArtist.value?.artist = $artist" }
            if (artist != null) {
                val newBookmark = if (shouldBeSubscribed) {
                    artist.bookmarkedAt ?: nowLocalDateTime()
                } else {
                    null
                }
                // Also set isPodcastChannel if subscribing from podcast context
                val updatedArtist = artist.copy(
                    bookmarkedAt = newBookmark,
                    isPodcastChannel = if (shouldBeSubscribed && isPodcastChannel) true else artist.isPodcastChannel
                )
                Logger.d { "[CHANNEL_TOGGLE] Updating existing artist: ${artist.id} -> bookmarkedAt=$newBookmark, isPodcastChannel=${updatedArtist.isPodcastChannel}" }
                database.update(updatedArtist)
            } else if (shouldBeSubscribed) {
                Logger.d { "[CHANNEL_TOGGLE] No existing artist, inserting new one" }
                artistPage.value?.artist?.let {
                    database.insert(
                        ArtistEntity(
                            id = artistId,
                            name = ArtistNameAliases.resolve(artistId, it.title),
                            channelId = it.channelId,
                            thumbnailUrl = it.thumbnail,
                            bookmarkedAt = nowLocalDateTime(),
                            isPodcastChannel = isPodcastChannel,
                        )
                    )
                    Logger.d { "[CHANNEL_TOGGLE] Inserted new artist: $artistId, isPodcastChannel=$isPodcastChannel" }
                } ?: Logger.d { "[CHANNEL_TOGGLE] artistPage?.artist is null, cannot insert" }
            } else {
                Logger.d { "[CHANNEL_TOGGLE] No artist and shouldBeSubscribed=false, nothing to do" }
            }

            Logger.d { "[CHANNEL_TOGGLE] Calling syncUtils.subscribeChannel($channelId, $shouldBeSubscribed)" }
            // Sync with YouTube (handles login check internally)
            syncUtils.subscribeChannel(channelId, shouldBeSubscribed)
        }
    }
}
