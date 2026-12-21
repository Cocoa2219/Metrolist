package com.metrolist.music.ios

import co.touchlab.kermit.Logger
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.utils.parseCookieString
import com.metrolist.music.constants.AddToPlaylistPosition
import com.metrolist.music.constants.AddToPlaylistPositionKey
import com.metrolist.music.constants.InnerTubeCookieKey
import com.metrolist.music.constants.YtmSyncKey
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.ioDispatcher
import com.metrolist.music.core.nowLocalDateTime
import com.metrolist.music.db.entities.ArtistEntity
import com.metrolist.music.db.entities.Event
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.PodcastEntity
import com.metrolist.music.extensions.toEnum
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.playback.IosPlayerController
import com.metrolist.music.utils.ArtistNameAliases
import com.metrolist.music.utils.SyncOperation
import com.metrolist.music.utils.dataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.FileSystem
import okio.Path.Companion.toPath
import platform.Foundation.NSURL

// Everything that changes the library: the database first, then YouTube Music when an account is
// logged in, as the Android menus and screens do.

private val scope =
    CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
            CoroutineExceptionHandler { _, e -> Logger.e(e, "LibraryActions") { "A library action failed" } },
    )

private val database get() = SharedDependencies.database
private val syncUtils get() = SharedDependencies.syncUtils

private fun act(block: suspend () -> Unit) {
    scope.launch { block() }
}

/**
 * Everything the star is on for: liked songs, saved albums and playlists (by their database and
 * YouTube ids), subscribed artists and podcasts, and episodes saved for later.
 */
fun likedIds(): Flow<List<String>> =
    flow {
        val database = SharedDependencies.database
        emitAll(
            combine(
                // The count is only what tells that the liked songs changed.
                database.likedSongsCount().map { database.likedSongIds() },
                database.albumsLikedByCreateDateAsc().map { albums -> albums.map { it.id } },
                database.artistsBookmarkedByCreateDateAsc().map { artists -> artists.map { it.id } },
                // The user's own playlists are not "liked": they are deleted, never unliked.
                database.playlistsByCreateDateAsc().map { playlists ->
                    playlists.filterNot { it.playlist.isEditable }.flatMap { listOfNotNull(it.id, it.playlist.browseId) }
                },
                combine(database.subscribedPodcasts(), database.savedPodcastEpisodesByCreateDateAsc()) { podcasts, episodes ->
                    podcasts.map { it.id } + episodes.map { it.id }
                },
            ) { songs, albums, artists, playlists, podcasts -> songs + albums + artists + playlists + podcasts },
        )
    }.catch {
        Logger.e(it, "LibraryActions") { "The liked items could not be read" }
        emit(emptyList())
    }.flowOn(Dispatchers.Default)

/** The songs added to the library, for the song menu's "Add to library". */
fun librarySongIds(): Flow<List<String>> =
    flow { emitAll(SharedDependencies.database.librarySongIds()) }
        .catch {
            Logger.e(it, "LibraryActions") { "The library songs could not be read" }
            emit(emptyList())
        }.flowOn(Dispatchers.Default)

/** Adds a song to the library or takes it out, storing it first if the library has never seen it. */
fun toggleSongInLibrary(item: Item) {
    if (item.kind == ItemKind.SONG) IosPlayerController.toggleLibrary(item.toMediaMetadata())
}

/** As Android's PlaylistMenu: the user's own playlists and the built-in ones have no like. */
fun canLike(item: Item): Boolean =
    item.kind != ItemKind.PLAYLIST ||
        !(item.isEditable || isAutoPlaylist(item.id) || item.id == YOUTUBE_LIKED_ID)

/** Likes or unlikes a song, saves or removes an album or playlist, subscribes to or unsubscribes from an artist or podcast. */
fun toggleLike(item: Item) {
    when (item.kind) {
        ItemKind.SONG -> IosPlayerController.toggleLike(item.toMediaMetadata())
        ItemKind.ALBUM -> act { toggleAlbum(item.id) }
        ItemKind.ARTIST -> act { toggleArtist(item) }
        ItemKind.PLAYLIST ->
            when {
                // As Android's YouTubePlaylistMenu: YouTube's Liked Music is the local liked songs, never saved as a playlist.
                isAutoPlaylist(item.id) || item.id == YOUTUBE_LIKED_ID -> Unit
                item.id.startsWith(PODCAST_ID_PREFIX) -> act { togglePodcast(item) }
                else -> act { togglePlaylist(item.id) }
            }
        ItemKind.OTHER -> Unit
    }
}

// As the Android album menu: an album the library has never seen is stored with its songs first.
private suspend fun toggleAlbum(id: String) {
    if (database.albumEntity(id) == null) database.insert(YouTube.album(id).getOrThrow())
    database.albumEntity(id)?.let { database.update(it.toggleLike()) }
}

private suspend fun toggleArtist(item: Item) {
    val stored = database.artistEntity(item.id)
    val artist =
        (stored ?: ArtistEntity(id = item.id, name = ArtistNameAliases.resolve(item.id, item.title), thumbnailUrl = item.thumbnail))
            .localToggleLike()
    if (stored == null) database.insert(artist) else database.update(artist)
    val channelId = artist.channelId ?: YouTube.getChannelId(item.id)
    if (channelId.isNotEmpty()) syncUtils.subscribeChannel(channelId, artist.bookmarkedAt != null)
}

// As OnlinePodcastStateHolder.toggleSubscription, for a podcast whose page is not open.
private suspend fun togglePodcast(item: Item) {
    val stored = database.podcast(item.id).first()
    val podcast =
        stored?.toggleBookmark()
            ?: PodcastEntity(id = item.id, title = item.title, author = item.subtitle, thumbnailUrl = item.thumbnail, bookmarkedAt = nowLocalDateTime())
    if (stored == null) database.insert(podcast) else database.update(podcast)
    syncUtils.savePodcast(item.id, podcast.inLibrary)
}

/** [id] is a database id or a YouTube playlist id. */
private suspend fun togglePlaylist(id: String) {
    val stored = (database.playlistBlocking(id) ?: database.playlistByBrowseId(id).first())?.playlist
    if (stored != null) {
        // The user's own playlists are deleted from their page, not unsaved.
        if (!stored.isEditable) database.update(stored.toggleLike())
        return
    }
    val page = YouTube.playlist(id).getOrThrow()
    val playlist = page.playlist
    val entity =
        PlaylistEntity(
            name = playlist.title,
            browseId = playlist.id,
            thumbnailUrl = playlist.thumbnail,
            isEditable = playlist.isEditable,
            remoteSongCount = playlist.songCountText?.let { Regex("""\d+""").find(it)?.value?.toIntOrNull() },
            playEndpointParams = playlist.playEndpoint?.params,
            shuffleEndpointParams = playlist.shuffleEndpoint?.params,
            radioEndpointParams = playlist.radioEndpoint?.params,
        ).toggleLike()
    val songs = allSongs(page).map { it.toMediaMetadata() }
    database.withTransaction {
        insert(entity)
        songs.forEach { insert(it) }
        playlistBlocking(entity.id)?.let { addSongsToPlaylist(it, songs.map { song -> song.id to song.setVideoId }) }
    }
}

/** The listens [removeFromLibrary] took out of the history, by song, for [restoreToLibrary]; only touched under [removedHistoryLock]. */
private val removedHistory = mutableMapOf<String, List<Event>>()
private val removedHistoryLock = Mutex()

/**
 * Takes [item] out of what [kind] lists; the list follows from the database. False when the row can
 * only be hidden: an artist that is not followed, and among the playlists the liked and
 * downloaded songs and the user's own, which are deleted from their page, after a question. The
 * history row is the song, so all of its listens go, as Android's Remove from history.
 */
fun removeFromLibrary(kind: LibraryKind, item: Item): Boolean {
    if (kind == LibraryKind.HISTORY) {
        act {
            removedHistoryLock.withLock {
                removedHistory[item.id] = database.eventsForSong(item.id)
                database.deleteEventsForSong(item.id)
            }
        }
        return true
    }
    if (kind == LibraryKind.DOWNLOADED) {
        removeDownload(item.id)
        return true
    }
    if (kind == LibraryKind.PLAYLISTS || kind == LibraryKind.ARTISTS) {
        // The caller needs the answer at once; it is one row by its key.
        val saved =
            try {
                runBlocking(ioDispatcher) {
                    if (kind == LibraryKind.ARTISTS) database.artistEntity(item.id)?.bookmarkedAt != null else savedPlaylist(item.id)
                }
            } catch (e: Throwable) {
                Logger.w("Could not read the ${kind.name.lowercase()} row ${item.id}", e, "LibraryActions")
                false
            }
        if (!saved) return false
    }
    act {
        when (kind) {
            LibraryKind.SONGS ->
                if (database.songEntity(item.id)?.inLibrary != null) IosPlayerController.toggleLibrary(item.toMediaMetadata())
            LibraryKind.ALBUMS -> if (database.albumEntity(item.id)?.bookmarkedAt != null) toggleAlbum(item.id)
            LibraryKind.ARTISTS -> if (database.artistEntity(item.id)?.bookmarkedAt != null) toggleArtist(item)
            else -> if (savedPlaylist(item.id)) togglePlaylist(item.id)
        }
    }
    return true
}

/** Undoes what [removeFromLibrary] took out for good; an item that is back already stays as it is. */
fun restoreToLibrary(kind: LibraryKind, item: Item) {
    act {
        when (kind) {
            LibraryKind.SONGS ->
                if (database.songEntity(item.id)?.inLibrary == null) IosPlayerController.toggleLibrary(item.toMediaMetadata())
            LibraryKind.ALBUMS -> if (database.albumEntity(item.id)?.bookmarkedAt == null) toggleAlbum(item.id)
            LibraryKind.ARTISTS -> if (database.artistEntity(item.id)?.bookmarkedAt == null) toggleArtist(item)
            LibraryKind.PLAYLISTS ->
                if (database.playlistBlocking(item.id)?.playlist?.let { !it.isEditable && it.bookmarkedAt == null } == true) {
                    togglePlaylist(item.id)
                }
            LibraryKind.HISTORY ->
                // Under the lock, so that a Redo cannot read the history before the listens are back.
                removedHistoryLock.withLock {
                    removedHistory.remove(item.id)?.let { events ->
                        database.withTransaction { events.forEach { insert(it) } }
                    }
                }
            else -> Unit
        }
    }
}

/** A playlist of someone else's that is saved to the library: the only kind that unsaving removes. */
private suspend fun savedPlaylist(id: String): Boolean =
    database.playlistBlocking(id)?.playlist?.let { !it.isEditable && it.bookmarkedAt != null } == true

/** Clears what [kind] lists for good; false when the rows can only be hidden (everything but the history and the downloads). */
fun clearLibrary(kind: LibraryKind): Boolean {
    when (kind) {
        LibraryKind.HISTORY -> act { database.clearListenHistory() }
        LibraryKind.DOWNLOADED -> removeAllDownloads()
        else -> return false
    }
    return true
}

private suspend fun syncsWithAccount(): Boolean {
    val settings = PlatformContext.INSTANCE.dataStore.data.first()
    return (settings[YtmSyncKey] ?: true) && "SAPISID" in parseCookieString(settings[InnerTubeCookieKey].orEmpty())
}

/** Whether a new playlist can also be created on YouTube Music: an account is logged in and sync is on. */
fun canSyncPlaylists(): Boolean =
    try {
        // Read once as the sheet opens; it is two settings.
        runBlocking(ioDispatcher) { syncsWithAccount() }
    } catch (e: Throwable) {
        Logger.w("Could not read the sync settings", e, "LibraryActions")
        false
    }

/**
 * The new playlist, also created on YouTube Music when [syncWithYouTube] and [canSyncPlaylists];
 * its browseId is null when YouTube Music did not take it. Null when it could not be stored.
 * [cover] is the file URL of a cover chosen on this device, null for the first song's artwork.
 */
@Throws(Throwable::class)
suspend fun createPlaylist(name: String, cover: String?, syncWithYouTube: Boolean): Item? {
    val playlist = PlaylistEntity(name = name, bookmarkedAt = nowLocalDateTime(), isEditable = true, thumbnailUrl = cover)
    val sync = syncWithYouTube && syncsWithAccount()
    // SyncUtils.createPlaylist's steps, awaited here: a timeout on its callback could fire before the
    // network call ends, and a retry would then make a second playlist.
    val browseId =
        if (sync) {
            try {
                YouTube.createPlaylist(name).takeIf { it.isNotBlank() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.e(e, "LibraryActions") { "Could not create the playlist on YouTube Music" }
                null
            }
        } else {
            null
        }
    val created = playlist.copy(browseId = browseId, isAutoSync = browseId != null)
    try {
        database.insert(created)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Logger.e(e, "LibraryActions") { "Could not store the new playlist" }
        return null
    }
    if (browseId != null && cover != null) pushCover(browseId, cover)
    return Item(created.id, ItemKind.PLAYLIST, name, null, cover, false, isEditable = true, browseId = browseId)
}

/** How many of [songIds] each of the [addablePlaylists] has already; those with none are left out. */
@Throws(Throwable::class)
suspend fun playlistDuplicateCounts(songIds: List<String>): Map<String, Int> {
    val ids = songIds.distinct()
    return database.playlistsByUpdatedDateAsc().first()
        .filter { it.playlist.isEditable }
        .associate { playlist -> playlist.id to ids.chunked(500).sumOf { database.playlistDuplicates(playlist.id, it).distinct().size } }
        .filterValues { it > 0 }
}

/**
 * Adds [songs] to the playlist, each once, and when [skipDuplicates] only those it does not have
 * yet; [LIKED_SONGS_ID] likes them instead. Throws when the playlist is gone.
 */
@Throws(Throwable::class)
suspend fun addToPlaylist(playlistId: String, songs: List<Item>, skipDuplicates: Boolean) {
    val metadata = songs.filter { it.kind == ItemKind.SONG }.map { it.toMediaMetadata() }.distinctBy { it.id }
    if (playlistId == LIKED_SONGS_ID) {
        metadata.forEach { if (database.songEntity(it.id)?.liked != true) IosPlayerController.toggleLike(it) }
        return
    }
    val playlist = database.playlistBlocking(playlistId) ?: error("Playlist $playlistId is gone")
    database.withTransaction { metadata.forEach { insert(it) } }
    val present =
        if (skipDuplicates) metadata.map { it.id }.chunked(500).flatMap { database.playlistDuplicates(playlistId, it) }.toSet() else emptySet()
    val ids = metadata.map { it.id }.filterNot { it in present }
    if (ids.isEmpty()) return
    val position = PlatformContext.INSTANCE.dataStore.data.first()[AddToPlaylistPositionKey].toEnum(AddToPlaylistPosition.BEGINNING)
    database.addSongsToPlaylist(playlist, ids.map { it to null }, prepend = position.prepend)
    playlist.playlist.browseId?.let { syncUtils.scheduleAddToPlaylist(it, playlist.id, ids) }
}

// The playlist edits follow Android's LocalPlaylistScreen, and like it only touch a playlist that can be edited.

private suspend fun editablePlaylist(playlistId: String): PlaylistEntity? =
    database.playlistBlocking(playlistId)?.playlist?.takeIf { it.isEditable }

/**
 * Saves Edit details. [cover] is the file URL of a cover chosen on this device, null for the first
 * song's artwork; it is only stored when [coverChanged], and a synced playlist's goes to YouTube Music too.
 * Throws when nothing was saved; else the key of the message for a change YouTube Music did not take, or null.
 */
@Throws(Throwable::class)
suspend fun editPlaylist(playlistId: String, name: String, cover: String?, coverChanged: Boolean): String? {
    if (name.isBlank()) error("Playlist $playlistId can't be edited")
    val playlist = editablePlaylist(playlistId) ?: error("Playlist $playlistId can't be edited")
    val thumbnailUrl = if (coverChanged) cover else playlist.thumbnailUrl
    database.update(playlist.copy(name = name, thumbnailUrl = thumbnailUrl, lastUpdateTime = nowLocalDateTime()))
    val browseId = playlist.browseId ?: return null
    if (name != playlist.name && YouTube.renamePlaylist(browseId, name).isFailure) return "playlist_rename_failed"
    if (coverChanged && !pushCover(browseId, cover)) return "playlist_cover_upload_failed"
    return null
}

/** Puts the device's cover file at [cover] on the YouTube Music playlist, or its own cover back when null. */
private suspend fun pushCover(browseId: String, cover: String?): Boolean {
    if (cover == null) return YouTube.removeThumbnailPlaylist(browseId).isSuccess
    val image = NSURL.URLWithString(cover)?.path?.let { path ->
        runCatching { FileSystem.SYSTEM.read(path.toPath()) { readByteArray() } }.getOrNull()
    } ?: return false
    return YouTube.uploadCustomThumbnailLink(browseId, image)
        .onFailure { Logger.e(it, "LibraryActions") { "Could not upload the playlist cover" } }
        .isSuccess
}

/** Also deletes the playlist on YouTube Music when it is one of the account's. */
fun deletePlaylist(playlistId: String) {
    act {
        val playlist = editablePlaylist(playlistId) ?: return@act
        database.delete(playlist)
        playlist.browseId?.let { YouTube.deletePlaylist(it) }
    }
}

/** [position] is the song's place in the playlist's own order, from 0. */
fun removeFromPlaylist(playlistId: String, position: Int, songId: String) =
    removePlaylistSongs(playlistId, listOf(position), listOf(songId))

/**
 * Takes out the songs at [positions] in one go: one by one they would shift each other's places.
 * A place no longer holding the matching one of [songIds] is left alone, so that a stale place never costs another song.
 */
fun removePlaylistSongs(playlistId: String, positions: List<Int>, songIds: List<String>) {
    act {
        val playlist = editablePlaylist(playlistId) ?: return@act
        for ((position, songId) in positions.zip(songIds).distinctBy { it.first }.sortedByDescending { it.first }) {
            val map = database.playlistSongMaps(playlistId, position)
                .firstOrNull { it.position == position && it.songId == songId } ?: continue
            database.withTransaction {
                move(playlistId, position, Int.MAX_VALUE)
                delete(map.copy(position = Int.MAX_VALUE))
            }
            playlist.browseId?.let { syncUtils.scheduleRemoveFromPlaylist(it, map.songId, playlistId) { map.setVideoId } }
        }
    }
}

/** Undoes [removeFromPlaylist]: the song goes back at [position]; nothing when the playlist is gone. */
fun restoreSongToPlaylist(playlistId: String, item: Item, position: Int) = restorePlaylistSongs(playlistId, listOf(item), listOf(position))

/** Undoes [removePlaylistSongs]: [items] go back at the matching [positions]. */
fun restorePlaylistSongs(playlistId: String, items: List<Item>, positions: List<Int>) {
    act {
        // Lowest place first, so that each song lands where it was; the playlist is read again each
        // time because the song count it carries places the next song.
        for ((item, position) in items.zip(positions).sortedBy { it.second }) {
            val playlist = database.playlistBlocking(playlistId)?.takeIf { it.playlist.isEditable } ?: return@act
            database.withTransaction { insert(item.toMediaMetadata()) }
            database.addSongsToPlaylist(playlist, listOf(item.id to null))
            val last = database.playlistSongMaps(playlistId, 0).lastOrNull()?.position ?: return@act
            database.withTransaction { move(playlistId, last, position.coerceAtMost(last)) }
            // ponytail: YouTube gets the song back at the end; its place there needs the setVideoId the sync brings.
            playlist.playlist.browseId?.let { syncUtils.scheduleAddToPlaylist(it, playlistId, listOf(item.id)) }
        }
    }
}

fun movePlaylistSong(playlistId: String, from: Int, to: Int) {
    if (from == to) return
    act {
        val playlist = editablePlaylist(playlistId) ?: return@act
        database.withTransaction { move(playlistId, from, to) }
        val browseId = playlist.browseId ?: return@act
        val maps = database.playlistSongMaps(playlistId, 0)
        maps.getOrNull(to)?.setVideoId?.let { YouTube.moveSongPlaylist(browseId, it, maps.getOrNull(to + 1)?.setVideoId) }
    }
}

/**
 * Brings the account's library in when one is logged in, sync is on and the last full sync is old
 * enough; does nothing otherwise. Called after the session is restored and after a login.
 */
fun startAccountSync() {
    runCatching { syncUtils.tryAutoSync() }
        .onFailure { Logger.e(it, "LibraryActions") { "The account sync could not be started" } }
}

/** The string key naming the step a running full sync is on; empty when none is running. */
fun fullSyncStep(): Flow<String> =
    syncUtils.fullSyncStep.map { step ->
        when (step) {
            SyncOperation.LikedSongs -> "liked_songs"
            SyncOperation.LibrarySongs, SyncOperation.UploadedSongs -> "songs"
            SyncOperation.LikedAlbums, SyncOperation.UploadedAlbums -> "albums"
            SyncOperation.ArtistsSubscriptions -> "artists"
            SyncOperation.PodcastSubscriptions -> "filter_podcasts"
            SyncOperation.EpisodesForLater -> "episodes_for_later"
            SyncOperation.SavedPlaylists -> "playlists"
            else -> ""
        }
    }

/** How a full sync the user started ended. */
enum class ManualSyncResult { SKIPPED, DONE, FAILED }

/**
 * A full sync with the account, whatever the age of the last one; returns when it is done.
 * [ManualSyncResult.SKIPPED] without an account or with sync off; [ManualSyncResult.FAILED] offline,
 * when the sync broke off, or when any of its steps gave up after its retries.
 */
@Throws(Throwable::class)
suspend fun syncNow(): ManualSyncResult {
    if (!syncsWithAccount()) return ManualSyncResult.SKIPPED
    if (!SharedDependencies.networkConnectivity.isCurrentlyConnected()) return ManualSyncResult.FAILED
    return if (syncUtils.performFullSyncSuspend().succeeded) ManualSyncResult.DONE else ManualSyncResult.FAILED
}

/** A running full sync's step: the string key naming it and its [number], from 1 to [count]. */
data class FullSyncStep(val key: String, val number: Int, val count: Int)

private val fullSyncSteps =
    listOf(
        SyncOperation.LikedSongs to "liked_songs",
        SyncOperation.LibrarySongs to "songs",
        SyncOperation.UploadedSongs to "sync_uploaded_songs",
        SyncOperation.LikedAlbums to "albums",
        SyncOperation.UploadedAlbums to "sync_uploaded_albums",
        SyncOperation.ArtistsSubscriptions to "artists",
        SyncOperation.PodcastSubscriptions to "filter_podcasts",
        SyncOperation.EpisodesForLater to "episodes_for_later",
        SyncOperation.SavedPlaylists to "playlists",
    )

/** The step a running full sync is on, each of the nine on its own; null when none is running. */
fun fullSyncProgress(): Flow<FullSyncStep?> =
    syncUtils.fullSyncStep.map { step ->
        val index = fullSyncSteps.indexOfFirst { it.first == step }
        if (index < 0) null else FullSyncStep(fullSyncSteps[index].second, index + 1, fullSyncSteps.size)
    }

/** Asks for what [kind] lists to be synced with the account; the rows follow as the sync writes them. */
fun syncLibrary(kind: LibraryKind) {
    // As on Android, only with sync on: the sync also applies the account's removals.
    act {
        if (!syncsWithAccount()) return@act
        when (kind) {
            LibraryKind.SONGS -> {
                syncUtils.syncLikedSongs()
                syncUtils.syncLibrarySongs()
            }
            LibraryKind.ALBUMS -> syncUtils.syncLikedAlbums()
            LibraryKind.ARTISTS -> syncUtils.syncArtistsSubscriptions()
            LibraryKind.PLAYLISTS -> syncUtils.syncSavedPlaylists()
            LibraryKind.DOWNLOADED, LibraryKind.HISTORY -> Unit
        }
    }
}

/** As Android's albums screen: the saved albums are asked for when the page opens, if sync with the account is on. */
fun syncAlbumsOnOpen() {
    act { if (syncsWithAccount()) syncUtils.syncLikedAlbums() }
}
