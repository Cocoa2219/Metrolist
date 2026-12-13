package com.metrolist.music.ios

import co.touchlab.kermit.Logger
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.pages.ArtistPage
import com.metrolist.innertube.pages.PlaylistPage
import com.metrolist.music.constants.SongSortDescendingKey
import com.metrolist.music.constants.SongSortType
import com.metrolist.music.constants.SongSortTypeKey
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.localizedString
import com.metrolist.music.db.entities.Album
import com.metrolist.music.db.entities.Artist
import com.metrolist.music.db.entities.Playlist
import com.metrolist.music.db.entities.Song
import com.metrolist.music.extensions.toEnum
import com.metrolist.music.playback.IosPlayerController
import com.metrolist.music.playback.SampleMode
import com.metrolist.music.playback.queues.YouTubeQueue
import com.metrolist.music.utils.dataStore
import com.metrolist.music.viewmodels.AlbumStateHolder
import com.metrolist.music.viewmodels.ArtistItemsStateHolder
import com.metrolist.music.viewmodels.ArtistStateHolder
import com.metrolist.music.viewmodels.AutoPlaylistStateHolder
import com.metrolist.music.viewmodels.LocalPlaylistStateHolder
import com.metrolist.music.viewmodels.OnlinePlaylistStateHolder
import com.metrolist.music.viewmodels.OnlinePodcastStateHolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

// The album, artist and playlist pages.

data class DetailState(
    val detail: Detail? = null,
    val isLoading: Boolean = true,
    /** With no [detail] the page could not be loaded; with one, it is shown from the library and could not be refreshed. */
    val error: String? = null,
    /** Albums and playlists: saved to the library. Artists: subscribed. */
    val inLibrary: Boolean = false,
    val isLiked: Boolean = false,
    val isLoadingMore: Boolean = false,
)

abstract class DetailModel : ScreenModel() {
    protected val mutableState = MutableStateFlow(DetailState())
    val state: StateFlow<DetailState> = mutableState.asStateFlow()

    /** Returns when the page can be shown; throws when it could not be loaded. */
    @Throws(Throwable::class)
    suspend fun awaitLoaded() {
        val loaded = state.first { !it.isLoading }
        if (loaded.detail == null) throw IllegalStateException(loaded.error ?: loadFailureText())
    }

    /** Asks for the next page of tracks; nothing happens when there is none or one is on its way. */
    open fun loadMore() {}

    /** Saves the page to the library or takes it out; an artist is subscribed to or unsubscribed from. */
    open fun toggleLibrary() {
        state.value.detail?.let { toggleLike(it.asItem()) }
    }

    /** [sample] answers with SampleMode on; [live] creates the shared holder and starts observing it. */
    protected fun failed() = DetailState(isLoading = false, error = localizedString("error_unknown"))

    protected fun start(sample: () -> Detail, live: () -> Unit) {
        if (SampleMode.isEnabled) {
            scope.launch {
                // A short pause so that the loading state can be seen.
                delay(200)
                mutableState.value = runCatching(sample).fold({ DetailState(it, isLoading = false) }, { failed() })
            }
        } else {
            runCatching(live).onFailure {
                Logger.e(it, "DetailModel") { "The page could not be created" }
                mutableState.value = failed()
            }
        }
    }
}

class AlbumModel(browseId: String) : DetailModel() {
    init {
        start({ SampleData.album(browseId) }) {
            val holder = AlbumStateHolder(scope, SharedDependencies.database, browseId)
            scope.launch {
                combine(holder.albumWithSongs, holder.otherVersions, holder.error) { stored, otherVersions, error ->
                    val album = stored?.album
                    DetailState(
                        detail = stored?.let {
                            val artist = it.artists.firstOrNull()
                            val artists = it.artists.joinToString { each -> each.name }.ifEmpty { null }
                            Detail(
                                title = it.album.title,
                                subtitle = artists,
                                thumbnail = it.album.thumbnailUrl,
                                tracks = it.songs.map(Song::toItem),
                                shelves = listOf(Shelf(localizedString("other_versions"), otherVersions.toItems()))
                                    .filter { shelf -> shelf.items.isNotEmpty() },
                                id = browseId,
                                kind = ItemKind.ALBUM,
                                artist = artists,
                                artistId = artist?.id,
                                year = it.album.year,
                                isExplicit = it.album.explicit,
                            )
                        },
                        isLoading = stored == null && error == null,
                        error = error?.let { loadFailureText() },
                        inLibrary = album?.bookmarkedAt != null,
                        isLiked = album?.likedDate != null,
                    )
                }.collect { mutableState.value = it }
            }
        }
    }
}

class ArtistModel(browseId: String) : DetailModel() {
    private var live: ArtistStateHolder? = null

    init {
        start({ SampleData.artist(browseId) }) {
            val holder =
                ArtistStateHolder(
                    scope, PlatformContext.INSTANCE, SharedDependencies.database, SharedDependencies.syncUtils, browseId,
                    isPodcastChannel = false,
                )
            live = holder
            val library =
                combine(holder.libraryArtist, holder.librarySongs, holder.libraryAlbums) { artist, songs, albums ->
                    Triple(artist, songs, albums)
                }
            scope.launch {
                combine(
                    holder.artistPage, library, holder.isChannelSubscribed, holder.error, settingsSnapshots(),
                ) { page, (artist, songs, albums), isSubscribed, error, settings ->
                    DetailState(
                        detail = if (page == null && artist == null) null else artistDetail(browseId, page, artist, songs, albums, settings),
                        isLoading = page == null && error == null,
                        error = error?.let { loadFailureText() },
                        inLibrary = isSubscribed,
                    )
                }.collect { mutableState.value = it }
            }
        }
    }

    // The holder also knows what the account says about the subscription, which the library may not have yet.
    override fun toggleLibrary() {
        live?.toggleChannelSubscription() ?: super.toggleLibrary()
    }

    /** Plays YouTube Music's shuffle of the whole artist, as Android's Shuffle button; false without the online page. */
    fun playShuffle(): Boolean {
        val endpoint = live?.artistPage?.value?.artist?.shuffleEndpoint ?: return false
        // The endpoint is shuffled already.
        IosPlayerController.playQueue(YouTubeQueue(endpoint), false)
        return true
    }

    /** Whether the online page offers the artist's radio, which Android's Radio button plays. */
    val hasRadio: Boolean
        get() = live?.artistPage?.value?.artist?.radioEndpoint != null

    /** Plays the artist's radio, as Android's Radio button; false without the online page or its radio. */
    fun playRadio(): Boolean {
        val endpoint = live?.artistPage?.value?.artist?.radioEndpoint ?: return false
        IosPlayerController.playQueue(YouTubeQueue(endpoint))
        return true
    }
}

/** The online [page], or with none (offline, never opened) what the library knows of the artist. */
private fun artistDetail(
    id: String,
    page: ArtistPage?,
    artist: Artist?,
    librarySongs: List<Song>,
    libraryAlbums: List<Album>,
    settings: SettingsSnapshot,
): Detail {
    val sections = page?.sections.orEmpty().map { section ->
        val items = section.items.toItems()
        Shelf(section.title, items, items.shelfStyle(), section.moreEndpoint?.let { "${it.browseId}:${it.params.orEmpty()}" })
    }
    // The first all-songs section is the artist's top songs; the page shows it as a track list.
    val topSongs = sections.firstOrNull { it.style == ShelfStyle.SONGS }
    val songs = librarySongs.map(Song::toItem)
    val fromLibrary = localizedString("from_your_library")
    val library =
        listOf(
            Shelf(fromLibrary, if (page == null) emptyList() else songs, ShelfStyle.SONGS),
            Shelf("$fromLibrary · ${localizedString("albums")}", libraryAlbums.map(Album::toItem)),
        ).filter { it.items.isNotEmpty() }
    return Detail(
        // A page cached before the cache kept the header comes back with a blank title.
        title = page?.artist?.title?.ifEmpty { null } ?: artist?.artist?.name.orEmpty(),
        subtitle =
            listOfNotNull(
                page?.subscriberCountText.takeIf { settings.isOn(BoolSetting.SHOW_ARTIST_SUBSCRIBER_COUNT) },
                page?.monthlyListenerCount.takeIf { settings.isOn(BoolSetting.SHOW_MONTHLY_LISTENERS) },
            ).joinToString(" · ").ifEmpty { null },
        thumbnail = page?.artist?.thumbnail ?: artist?.artist?.thumbnailUrl,
        tracks = if (page == null) songs else topSongs?.items.orEmpty(),
        // The library shelves come last: the page takes its "latest release" from the first album it finds.
        shelves = sections.filter { it !== topSongs } + library,
        id = id,
        kind = ItemKind.ARTIST,
        about = page?.description.takeIf { settings.isOn(BoolSetting.SHOW_ARTIST_DESCRIPTION) },
        tracksMoreEndpoint = topSongs?.moreEndpoint,
        tracksFromLibrary = page == null,
    )
}

/** A YouTube playlist, a podcast, a playlist of the library by its database id, or a built-in playlist ([isAutoPlaylist]). */
class PlaylistModel(private val playlistId: String) : DetailModel() {
    private var online: OnlinePlaylistStateHolder? = null
    private var podcast: OnlinePodcastStateHolder? = null

    init {
        start({ SampleData.playlist(playlistId) }) {
            if (isAutoPlaylist(playlistId)) {
                observeAuto()
            } else if (playlistId.startsWith(PODCAST_ID_PREFIX)) {
                observePodcast()
            } else {
                scope.launch {
                    try {
                        // Database ids and YouTube ids do not overlap: a row with this id is a library playlist.
                        val stored = SharedDependencies.database.playlist(playlistId).first()
                        val onlineId = if (stored == null) playlistId else stored.onlineId()
                        if (onlineId == null) observeLocal() else observeOnline(onlineId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        Logger.e(e, "PlaylistModel") { "The playlist could not be created" }
                        mutableState.value = failed()
                    }
                }
            }
        }
    }

    private fun observeAuto() {
        val songs: Flow<List<Song>> =
            when (playlistId) {
                CACHED_SONGS_ID -> cachedSongs()
                TOP_SONGS_ID -> topSongs()
                else ->
                    AutoPlaylistStateHolder(scope, PlatformContext.INSTANCE, SharedDependencies.database, SharedDependencies.syncUtils, playlistId)
                        .likedSongs
            }
        scope.launch {
            songs.settled().collect { list ->
                mutableState.value = DetailState(libraryDetail(autoPlaylistTitle(playlistId), null, list), isLoading = false)
            }
        }
    }

    private fun observeLocal() {
        val holder = LocalPlaylistStateHolder(scope, PlatformContext.INSTANCE, SharedDependencies.database, playlistId)
        scope.launch {
            // A playlist that was shown and is gone has been deleted elsewhere: no longer loading.
            var loaded = false
            // A synced playlist's description is only on YouTube Music; the holder fetches its page anyway.
            combine(holder.playlist, holder.playlistSongs.settled(), holder.onlinePlaylist) { playlist, songs, online ->
                if (playlist != null) loaded = true
                DetailState(
                    detail = playlist?.let {
                        libraryDetail(it.title, it.thumbnails.firstOrNull(), songs.map { each -> each.song })
                            .copy(
                                isEditable = it.playlist.isEditable,
                                browseId = it.playlist.browseId,
                                trackPositions = songs.map { each -> each.map.position },
                                about = online?.description,
                            )
                    },
                    isLoading = playlist == null && !loaded,
                    inLibrary = playlist?.playlist?.bookmarkedAt != null,
                )
            }.collect { mutableState.value = it }
        }
    }

    /** YouTube leaves the album out of some playlist rows; the song's copy in the library may know it (View album). */
    private suspend fun List<Item>.withLibraryAlbums(): List<Item> {
        val missing = filter { it.kind == ItemKind.SONG && it.albumId == null }.map { it.id }
        if (missing.isEmpty()) return this
        val albums = missing.chunked(500)
            .flatMap { SharedDependencies.database.getSongsByIds(it) }
            .mapNotNull { song -> song.song.albumId?.let { albumId -> song.id to (albumId to song.song.albumName) } }
            .toMap()
        if (albums.isEmpty()) return this
        return map { item ->
            albums[item.id]?.let { (albumId, name) -> item.copy(albumId = albumId, album = item.album ?: name) } ?: item
        }
    }

    private fun libraryDetail(title: String, thumbnail: String?, songs: List<Song>) =
        Detail(title, null, thumbnail, songs.map(Song::toItem), emptyList(), playlistId, ItemKind.PLAYLIST)

    private fun observeOnline(playlistId: String) {
        val holder = OnlinePlaylistStateHolder(scope, PlatformContext.INSTANCE, SharedDependencies.database, playlistId)
        online = holder
        val progress = combine(holder.isLoading, holder.isLoadingMore, holder.error) { isLoading, isLoadingMore, error ->
            Triple(isLoading, isLoadingMore, error)
        }
        scope.launch {
            combine(holder.playlist, holder.playlistSongs, progress, holder.dbPlaylist) { playlist, songs, (isLoading, isLoadingMore, error), saved ->
                DetailState(
                    detail = playlist?.let {
                        val item = it.toItem()
                        Detail(
                            title = item.title,
                            subtitle = item.subtitle,
                            thumbnail = item.thumbnail,
                            tracks = songs.toItems().withLibraryAlbums(),
                            shelves = emptyList(),
                            id = playlistId,
                            kind = ItemKind.PLAYLIST,
                            artist = it.author?.name,
                            about = it.description,
                        )
                    },
                    isLoading = isLoading,
                    error = error?.let { loadFailureText() },
                    inLibrary = saved?.playlist?.bookmarkedAt != null,
                    isLoadingMore = isLoadingMore,
                )
            }.collect { mutableState.value = it }
        }
    }

    private fun observePodcast() {
        val holder = OnlinePodcastStateHolder(scope, SharedDependencies.database, SharedDependencies.syncUtils, playlistId)
        podcast = holder
        scope.launch {
            combine(holder.podcast, holder.episodes, holder.libraryPodcast, holder.isLoading, holder.error) { podcast, episodes, saved, isLoading, error ->
                DetailState(
                    detail = podcast?.let {
                        Detail(
                            title = it.title,
                            subtitle = it.author?.name,
                            thumbnail = it.thumbnail,
                            tracks = episodes.toItems(),
                            shelves = emptyList(),
                            id = playlistId,
                            kind = ItemKind.PLAYLIST,
                            artist = it.author?.name,
                        )
                    },
                    isLoading = isLoading,
                    error = error?.let { loadFailureText() },
                    inLibrary = saved?.inLibrary == true,
                )
            }.collect { mutableState.value = it }
        }
    }

    // The holder also fetches the remaining pages on its own; this takes over when that stopped on a failure.
    override fun loadMore() {
        online?.loadMoreSongs()
    }

    // A podcast is subscribed to through its holder, which knows its channel; the rest are saved as playlists.
    override fun toggleLibrary() {
        podcast?.toggleSubscription() ?: super.toggleLibrary()
    }
}

/** An artist section's "see all": [endpoint] is a [Shelf.moreEndpoint]. */
class ArtistItemsModel(endpoint: String) : ScreenModel() {
    private val holder =
        ArtistItemsStateHolder(scope, PlatformContext.INSTANCE, endpoint.substringBefore(':'), endpoint.substringAfter(':', "").ifEmpty { null })

    val state: StateFlow<ArtistItemsState> =
        combine(holder.itemsPage, holder.failed) { page, failed ->
            ArtistItemsState(page?.items.orEmpty().toItems(), page != null, failed, !failed && page?.continuation != null, page?.continuation)
        }.stateIn(scope, SharingStarted.Eagerly, ArtistItemsState())

    fun loadMore() = holder.loadMore()
}

/**
 * [items] is empty until the first page is in; [hasMore] says a further page is there to load.
 * [continuation] changes with every page, even one that adds no items once filtered.
 */
data class ArtistItemsState(
    val items: List<Item> = emptyList(),
    val loaded: Boolean = false,
    val failed: Boolean = false,
    val hasMore: Boolean = false,
    val continuation: String? = null,
)

/** The songs an item stands for: itself, all of an album's or playlist's tracks, or an artist's top songs. */
@Throws(Throwable::class)
suspend fun tracksOf(item: Item): List<Item> =
    when {
        item.kind == ItemKind.SONG -> listOf(item)
        item.kind == ItemKind.OTHER -> emptyList()
        sampleMode ->
            sample {
                when (item.kind) {
                    ItemKind.ALBUM -> album(item.id)
                    ItemKind.PLAYLIST -> playlist(item.id)
                    else -> artist(item.id)
                }.tracks
            }
        // A stored album also works offline, as Android's album menu does.
        item.kind == ItemKind.ALBUM ->
            SharedDependencies.database.albumWithSongs(item.id).first()?.songs?.takeIf { it.isNotEmpty() }?.map(Song::toItem)
                ?: YouTube.album(item.id).getOrThrow().songs.toItems()
        item.kind == ItemKind.PLAYLIST -> playlistSongs(item.id)
        else ->
            YouTube.artist(item.id).getOrThrow().sections.map { it.items.toItems() }
                .firstOrNull { it.shelfStyle() == ShelfStyle.SONGS }.orEmpty()
    }

/** As Android's library: a saved playlist whose songs were never stored is shown from its online page, the id of which this is. */
private fun Playlist.onlineId(): String? = playlist.browseId.takeIf { !playlist.isEditable && songCount == 0 }

/** [id] is a built-in playlist, a podcast, a library playlist's database id or a YouTube playlist id. */
private suspend fun playlistSongs(id: String): List<Item> {
    val database = SharedDependencies.database
    if (id == CACHED_SONGS_ID) return cachedSongs().first().map(Song::toItem)
    if (id == TOP_SONGS_ID) return topSongs().first().map(Song::toItem)
    if (id == LIKED_SONGS_ID || id == DOWNLOADED_SONGS_ID) {
        val prefs = PlatformContext.INSTANCE.dataStore.data.first()
        val sort = prefs[SongSortTypeKey].toEnum(SongSortType.CREATE_DATE)
        val desc = prefs[SongSortDescendingKey] ?: true
        val songs = if (id == LIKED_SONGS_ID) database.likedSongs(sort, desc) else database.downloadedSongs(sort, desc)
        return songs.first().map(Song::toItem)
    }
    if (id.startsWith(PODCAST_ID_PREFIX)) return YouTube.podcast(id).getOrThrow().episodes.toItems()
    val stored = database.playlist(id).first()
    val onlineId = if (stored == null) id else stored.onlineId()
    return if (onlineId == null) {
        database.playlistSongs(id).first().map { it.song.toItem() }
    } else {
        allSongs(YouTube.playlist(onlineId).getOrThrow()).toItems()
    }
}

/** The songs of [page] and of every page after it. */
internal suspend fun allSongs(page: PlaylistPage): List<SongItem> {
    val songs = page.songs.toMutableList()
    var continuation = page.songsContinuation
    while (continuation != null) {
        // A page that fails ends the list: the songs so far are still worth having.
        val next = YouTube.playlistContinuation(continuation).getOrNull() ?: break
        songs += next.songs
        continuation = next.continuation
    }
    return songs.distinctBy(SongItem::id)
}

/**
 * Takes [songId] out of the user's own playlist [playlistId], for a swipe on its page: the rows there
 * may be sorted, so the song's place is looked up. A song that is in the playlist twice loses its first entry.
 * Returns that place, for [restoreSongToPlaylist], or null when nothing was removed.
 */
@Throws(Throwable::class)
suspend fun removeSongFromPlaylist(playlistId: String, songId: String): Int? {
    if (SampleMode.isEnabled) return null
    val map = SharedDependencies.database.playlistSongMaps(playlistId, 0).firstOrNull { it.songId == songId } ?: return null
    removeFromPlaylist(playlistId, map.position, map.songId)
    return map.position
}
