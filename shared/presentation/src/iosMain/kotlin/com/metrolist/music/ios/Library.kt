@file:OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)

package com.metrolist.music.ios

import androidx.datastore.preferences.core.Preferences
import co.touchlab.kermit.Logger
import com.metrolist.music.constants.AlbumSortType
import com.metrolist.music.constants.ArtistSortType
import com.metrolist.music.constants.HideExplicitKey
import com.metrolist.music.constants.HideVideoSongsKey
import com.metrolist.music.constants.HideYoutubeShortsKey
import com.metrolist.music.constants.MyTopFilter
import com.metrolist.music.constants.PlaylistSortType
import com.metrolist.music.constants.ShowCachedPlaylistKey
import com.metrolist.music.constants.ShowDownloadedPlaylistKey
import com.metrolist.music.constants.ShowLikedPlaylistKey
import com.metrolist.music.constants.ShowTopPlaylistKey
import com.metrolist.music.constants.SongSortType
import com.metrolist.music.constants.TopSize
import com.metrolist.music.constants.toLocalDateTime
import com.metrolist.music.core.nowLocalDateTime
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.localizedString
import com.metrolist.music.db.entities.Album
import com.metrolist.music.db.entities.Artist
import com.metrolist.music.db.entities.Playlist
import com.metrolist.music.db.entities.Song
import com.metrolist.music.extensions.filterExplicit
import com.metrolist.music.extensions.filterExplicitAlbums
import com.metrolist.music.extensions.filterVideoSongs
import com.metrolist.music.extensions.filterYoutubeShorts
import com.metrolist.music.playback.IosPlayer
import com.metrolist.music.playback.SampleMode
import com.metrolist.music.playback.cachedSongIds
import com.metrolist.music.utils.dataStore
import com.metrolist.music.viewmodels.HistoryStateHolder
import com.metrolist.music.viewmodels.LibraryAlbumsStateHolder
import com.metrolist.music.viewmodels.LibraryArtistsStateHolder
import com.metrolist.music.viewmodels.LibraryMixStateHolder
import com.metrolist.music.viewmodels.StatsStateHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.withIndex
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

// The library read from the database. Each flow is cold: its state holders are created when Swift
// starts iterating and end with that task.

/** The playlist id of the downloaded songs; like [LIKED_SONGS_ID] it is not a row of the database. */
const val DOWNLOADED_SONGS_ID = "downloaded"

/** The songs in the song cache; not a row of the database either. */
const val CACHED_SONGS_ID = "cached"

/** The most played songs (My Top); not a row of the database either. */
const val TOP_SONGS_ID = "top"

/** The playlists the app makes itself: never saved, liked, shared, edited or deleted. */
fun isAutoPlaylist(id: String): Boolean = id == LIKED_SONGS_ID || id == DOWNLOADED_SONGS_ID || id == CACHED_SONGS_ID || id == TOP_SONGS_ID

/** YouTube's Liked Music playlist: the library shows it as [LIKED_SONGS_ID], and hides a copy saved as a playlist. */
internal const val YOUTUBE_LIKED_ID = "LM"

private const val PINNED_COUNT = 6

/**
 * SONGS are the songs in the library, newest first (the liked songs are the [LIKED_SONGS_ID] playlist);
 * HISTORY is most recent first, each song once. With SampleMode on, SONGS are the sample's liked songs.
 */
fun libraryItems(kind: LibraryKind): Flow<List<Item>> =
    if (sampleMode) {
        sampleFlow { libraryItems(kind) }
    } else {
        holderFlow(emptyList()) { scope ->
            val context = PlatformContext.INSTANCE
            val database = SharedDependencies.database
            val syncUtils = SharedDependencies.syncUtils
            when (kind) {
                LibraryKind.SONGS -> songItems(database.songs(SongSortType.CREATE_DATE, true))
                LibraryKind.DOWNLOADED -> songItems(database.downloadedSongs(SongSortType.CREATE_DATE, true))
                // Android's filter and sort settings have no control on iOS (they can arrive with a restored
                // backup), so these lists are always the saved items, newest first. The holders are kept for
                // their background refresh of missing details.
                LibraryKind.ALBUMS -> {
                    LibraryAlbumsStateHolder(scope, context, database, syncUtils)
                    combine(database.albumsLiked(AlbumSortType.CREATE_DATE, true), setting(HideExplicitKey)) { albums, hideExplicit ->
                        albums.filterExplicitAlbums(hideExplicit).map(Album::toItem)
                    }.settled()
                }
                LibraryKind.ARTISTS -> {
                    LibraryArtistsStateHolder(scope, context, database, syncUtils)
                    database.artistsBookmarked(ArtistSortType.CREATE_DATE, true).map { it.map(Artist::toItem) }.settled()
                }
                LibraryKind.PLAYLISTS ->
                    combine(
                        combine(database.playlists(PlaylistSortType.CREATE_DATE, true), setting(HideYoutubeShortsKey)) { playlists, hideShorts ->
                            playlists.filterYoutubeShorts(hideShorts)
                        }.settled(),
                        autoPlaylists(),
                    ) { playlists, auto ->
                        auto + playlists.filterNot { it.playlist.browseId == YOUTUBE_LIKED_ID }.map(Playlist::toItem)
                    }
                LibraryKind.HISTORY ->
                    HistoryStateHolder(scope, context, database).events
                        .map { groups -> groups.values.flatten().map { it.song.toItem() }.distinctBy { it.id } }
                        .settled()
            }
        }
    }

/** The playlists songs can be added to, the user's own, most recently changed first: adding songs counts as a change. */
fun addablePlaylists(): Flow<List<Item>> =
    if (sampleMode) {
        sampleFlow { addablePlaylists() }
    } else {
        holderFlow(emptyList()) {
            SharedDependencies.database.playlistsByUpdatedDateAsc()
                .map { playlists -> playlists.filter { it.playlist.isEditable && it.playlist.browseId != YOUTUBE_LIKED_ID }.reversed().map(Playlist::toItem) }
        }
    }

/** The Library tab's root: the first playlists as pins, then everything saved, newest first. */
fun libraryOverview(): Flow<LibraryOverview> =
    if (sampleMode) {
        sampleFlow { libraryOverview() }
    } else {
        holderFlow(LibraryOverview(emptyList(), emptyList())) { scope ->
            val holder = LibraryMixStateHolder(scope, PlatformContext.INSTANCE, SharedDependencies.database, SharedDependencies.syncUtils)
            combine(holder.playlists, holder.albums, holder.artists, autoPlaylists()) { all, albums, artists, auto ->
                val playlists = all.filterNot { it.playlist.browseId == YOUTUBE_LIKED_ID }
                // The dates Android's library mix sorts by.
                val dated =
                    playlists.map { it.playlist.createdAt to it.toItem() } +
                        albums.map { it.album.bookmarkedAt to it.toItem() } +
                        artists.map { it.artist.bookmarkedAt to it.toItem() }
                LibraryOverview(
                    pinned = (auto + playlists.map(Playlist::toItem)).take(PINNED_COUNT),
                    recentlyAdded = dated.sortedByDescending { it.first }.map { it.second },
                )
            }
        }
    }

/** The sample answer after a short pause, and again whenever the sample library or the favourites change. */
private fun <T> sampleFlow(answer: SampleData.() -> T): Flow<T> =
    combine(SampleData.version, IosPlayer.state.map { it.favouriteIds }.distinctUntilChanged()) { _, _ -> SampleData.answer() }
        .onStart { delay(200) }

/** What [create] returns, with a scope for its state holders that ends when the collection does; [fallback] if the library cannot be read. */
private fun <T> holderFlow(fallback: T, create: (CoroutineScope) -> Flow<T>): Flow<T> =
    channelFlow {
        // A supervisor, so that a holder's failed background refresh does not end the list.
        create(CoroutineScope(coroutineContext + SupervisorJob(coroutineContext.job))).collect { send(it) }
    }.catch {
        Logger.e(it, "Library") { "The library could not be read" }
        emit(fallback)
    }.flowOn(Dispatchers.Default)

private fun setting(key: Preferences.Key<Boolean>): Flow<Boolean> =
    PlatformContext.INSTANCE.dataStore.data.map { it[key] ?: false }.distinctUntilChanged()

/**
 * A holder's list is empty until the database has answered. This holds that first empty list back
 * for a moment, so that a screen does not show its empty state before its rows.
 */
internal fun <T> Flow<List<T>>.settled(): Flow<List<T>> =
    withIndex().debounce { if (it.index == 0 && it.value.isEmpty()) 300L else 0L }.map { it.value }

private fun songItems(songs: Flow<List<Song>>): Flow<List<Item>> =
    combine(songs, hiddenSongKinds()) { list, (hideExplicit, hideVideoSongs) ->
        list.filterExplicit(hideExplicit).filterVideoSongs(hideVideoSongs).map(Song::toItem)
    }

/** The Liked, Downloaded, Cached and My Top playlists, each unless its setting hides it. */
private fun autoPlaylists(): Flow<List<Item>> =
    PlatformContext.INSTANCE.dataStore.data
        .map { prefs ->
            listOf(
                LIKED_SONGS_ID to ShowLikedPlaylistKey,
                DOWNLOADED_SONGS_ID to ShowDownloadedPlaylistKey,
                CACHED_SONGS_ID to ShowCachedPlaylistKey,
                TOP_SONGS_ID to ShowTopPlaylistKey,
            ).filter { (_, key) -> prefs[key] ?: true }.map { it.first }
        }
        .distinctUntilChanged()
        .map { ids -> ids.map(::autoPlaylistItem) }

internal fun autoPlaylistTitle(id: String): String =
    localizedString(
        when (id) {
            LIKED_SONGS_ID -> "liked_songs"
            CACHED_SONGS_ID -> "cached_playlist"
            TOP_SONGS_ID -> "my_top"
            else -> "offline"
        },
    )

private fun autoPlaylistItem(id: String) = Item(id, ItemKind.PLAYLIST, autoPlaylistTitle(id), null, null, false)

/** Every cached song the library knows, most recently used first; it follows the cache as songs come and go. */
internal fun cachedSongs(): Flow<List<Song>> =
    combine(cachedSongIds(), hiddenSongKinds()) { ids, hidden -> ids to hidden }
        .flatMapLatest { (ids, hidden) ->
            flow {
                val byId: Map<String, Song> = if (ids.isEmpty()) emptyMap() else SharedDependencies.database.getSongsByIds(ids).associateBy { it.id }
                emit(ids.mapNotNull(byId::get).filterExplicit(hidden.first).filterVideoSongs(hidden.second))
            }
        }.flowOn(Dispatchers.Default)

/** As Android's My Top: the most played songs of all time, as many as the TopSize setting says. */
internal fun topSongs(): Flow<List<Song>> =
    combine(
        PlatformContext.INSTANCE.dataStore.data.map { it[TopSize]?.toIntOrNull() ?: 50 }.distinctUntilChanged(),
        hiddenSongKinds(),
    ) { size, hidden -> size to hidden }
        .flatMapLatest { (size, hidden) ->
            SharedDependencies.database.mostPlayedSongs(MyTopFilter.ALL_TIME.toLocalDateTime(), limit = size, toTimeStamp = nowLocalDateTime())
                .map { it.filterExplicit(hidden.first).filterVideoSongs(hidden.second) }
        }

/** Whether explicit songs and music videos are hidden. */
private fun hiddenSongKinds(): Flow<Pair<Boolean, Boolean>> =
    PlatformContext.INSTANCE.dataStore.data
        .map { (it[HideExplicitKey] ?: false) to (it[HideVideoSongsKey] ?: false) }
        .distinctUntilChanged()

/** How far back the stats look, in the order of the shared StatPeriod. */
enum class StatsPeriod { WEEK, MONTH, THREE_MONTHS, SIX_MONTHS, YEAR, ALL }

data class StatsState(
    val period: StatsPeriod = StatsPeriod.WEEK,
    /** The most played songs, artists and albums of [period]; one with nothing in it is left out. */
    val shelves: List<Shelf> = emptyList(),
    val isLoading: Boolean = true,
)

/** The Stats page on the shared stats holder, or over the sample catalogue with SampleMode on. */
class StatsModel : ScreenModel() {
    private val holder: StatsStateHolder? =
        if (SampleMode.isEnabled) {
            null
        } else {
            runCatching { StatsStateHolder(scope, PlatformContext.INSTANCE, SharedDependencies.database) }
                .onFailure { Logger.e(it, "StatsModel") { "The stats could not be created" } }
                .getOrNull()
        }

    private val period = MutableStateFlow(StatsPeriod.WEEK)
    private val _state = MutableStateFlow(StatsState())
    val state: StateFlow<StatsState> = _state.asStateFlow()

    init {
        val shelves =
            if (holder != null) {
                combine(holder.mostPlayedSongs, holder.mostPlayedArtists, holder.mostPlayedAlbums) { songs, artists, albums ->
                    statsShelves(songs.map(Song::toItem), artists.map(Artist::toItem), albums.map(Album::toItem))
                }.settled()
            } else {
                flow {
                    // A short pause so that the loading state can be seen.
                    delay(200)
                    emit(if (SampleMode.isEnabled) SampleData.stats().let { (songs, artists, albums) -> statsShelves(songs, artists, albums) } else emptyList())
                }
            }
        scope.launch {
            combine(period, shelves) { period, list -> StatsState(period, list, isLoading = false) }.collect { _state.value = it }
        }
    }

    fun setPeriod(period: StatsPeriod) {
        this.period.value = period
        // The holder starts out on its continuous option, where the index is a StatPeriod.
        holder?.indexChips?.value = period.ordinal
    }
}

private fun statsShelves(songs: List<Item>, artists: List<Item>, albums: List<Item>): List<Shelf> =
    listOf(
        Shelf(localizedString("most_played_songs"), songs, ShelfStyle.SONGS),
        Shelf(localizedString("most_played_artists"), artists),
        Shelf(localizedString("most_played_albums"), albums),
    ).filter { it.items.isNotEmpty() }
