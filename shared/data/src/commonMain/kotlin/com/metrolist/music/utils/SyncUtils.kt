/**
 * Metrolist Project (C) 2026
 * OuterTune Project Copyright (C) 2025
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import co.touchlab.kermit.Logger
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.AlbumItem
import com.metrolist.innertube.models.ArtistItem
import com.metrolist.innertube.models.PlaylistItem
import com.metrolist.innertube.models.PodcastItem
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.pages.PlaylistPage
import com.metrolist.innertube.utils.completed
import com.metrolist.innertube.utils.parseCookieString
import com.metrolist.lastfm.LastFM
import com.metrolist.music.constants.InnerTubeCookieKey
import com.metrolist.music.constants.LastFMUseSendLikes
import com.metrolist.music.constants.LastFullSyncKey
import com.metrolist.music.constants.SYNC_COOLDOWN
import com.metrolist.music.constants.YtmSyncKey
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.currentTimeMillis
import com.metrolist.music.core.ioDispatcher
import com.metrolist.music.core.minusSeconds
import com.metrolist.music.core.nowLocalDateTime
import com.metrolist.music.core.toEpochSecondsUtc
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.ArtistEntity
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.PlaylistSongMap
import com.metrolist.music.db.entities.PodcastEntity
import com.metrolist.music.db.entities.SetVideoIdEntity
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.extensions.collectLatest
import com.metrolist.music.models.isSongInVideo
import com.metrolist.music.models.toMediaMetadata
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

sealed class SyncOperation {
    data object FullSync : SyncOperation()
    data object LikedSongs : SyncOperation()
    data object LibrarySongs : SyncOperation()
    data object UploadedSongs : SyncOperation()
    data object LikedAlbums : SyncOperation()
    data object UploadedAlbums : SyncOperation()
    data object ArtistsSubscriptions : SyncOperation()
    data object PodcastSubscriptions : SyncOperation()
    data object EpisodesForLater : SyncOperation()
    data object SavedPlaylists : SyncOperation()
    data object AutoSyncPlaylists : SyncOperation()
    data class SinglePlaylist(val browseId: String, val playlistId: String) : SyncOperation()
    data class LikeSong(val song: SongEntity) : SyncOperation()
    data class SubscribeChannel(val channelId: String, val subscribe: Boolean) : SyncOperation()
    data class SavePodcast(val podcastId: String, val save: Boolean) : SyncOperation()
    data class SaveEpisode(val episodeId: String, val save: Boolean, val setVideoId: String?) : SyncOperation()
    data object ClearPodcastData : SyncOperation()
}

internal fun hasCompleteLikedSongsResponse(
    fetchedCount: Int,
    advertisedCount: Int?,
) = advertisedCount == null || fetchedCount >= advertisedCount

/**
 * Local items to drop because they were removed on YouTube: present in the previous complete
 * remote snapshot but absent now. Items never seen remotely (local-only additions) are kept.
 */
internal fun idsRemovedRemotely(
    localIds: Collection<String>,
    previousRemoteIds: Set<String>?,
    remoteIds: Set<String>,
): Set<String> =
    if (previousRemoteIds == null) emptySet() else localIds.filterTo(mutableSetOf()) { it in previousRemoteIds && it !in remoteIds }

internal fun localSongIndexesAbsentFromRemote(
    localSongIds: List<String>,
    remoteSongIds: List<String>,
): List<Int> {
    // Consume occurrences individually because playlists can deliberately contain duplicates.
    val remainingRemote = remoteSongIds.groupingBy { it }.eachCount().toMutableMap()
    return localSongIds.indices.filter { index ->
        val songId = localSongIds[index]
        val remaining = remainingRemote[songId] ?: 0
        if (remaining == 0) {
            true
        } else {
            remainingRemote[songId] = remaining - 1
            false
        }
    }
}

internal fun isGenuineEmptyPlaylist(page: PlaylistPage): Boolean {
    if (page.songs.isNotEmpty()) return false
    val advertised = page.playlist.songCountText?.let {
        Regex("""\d+""").find(it)?.value?.toIntOrNull()
    } ?: return false
    return advertised == 0
}

/**
 * Decides which local rows survive a playlist sync. Confirmed rows (non-null
 * setVideoId) claim the exact remote occurrence carrying their setVideoId, so a
 * deleted-and-readded song is never mistaken for its old copy. A confirmed row
 * with no matching remote occurrence was deleted on YouTube and is dropped so the
 * deletion propagates. Only pending rows (null setVideoId) can survive: they match
 * by songId against the leftover remote occurrences, and those without a match are
 * preserved as pending local additions.
 */
internal fun preservedLocalSongs(
    localSongs: List<PlaylistSongMap>,
    remoteIds: List<String>,
    remoteSetVideoIds: List<String?>,
): List<PlaylistSongMap> {
    require(remoteIds.size == remoteSetVideoIds.size)
    val consumedRemote = BooleanArray(remoteIds.size)
    val consumedLocal = BooleanArray(localSongs.size)

    // Confirmed rows claim the exact remote occurrence carrying their setVideoId.
    val remoteBySetVideoId = mutableMapOf<String, ArrayDeque<Int>>()
    remoteIds.indices.forEach { index ->
        remoteSetVideoIds[index]?.let { setVideoId ->
            remoteBySetVideoId.getOrPut(setVideoId) { ArrayDeque() }.add(index)
        }
    }
    localSongs.forEachIndexed { index, row ->
        val claimed = row.setVideoId?.let { remoteBySetVideoId[it]?.removeFirstOrNull() }
        if (claimed != null) {
            consumedLocal[index] = true
            consumedRemote[claimed] = true
        }
    }

    // Only pending rows can survive. They match by songId against the leftover remote occurrences.
    val pending = localSongs.indices.filter {
        !consumedLocal[it] && localSongs[it].setVideoId == null
    }
    val remaining = remoteIds.indices.filterNot { consumedRemote[it] }.map(remoteIds::get)
    return localSongIndexesAbsentFromRemote(pending.map { localSongs[it].songId }, remaining)
        .map { pending[it] }
        .map(localSongs::get)
}

/**
 * Positional backfill of YouTube setVideoIds for playlists whose local and remote
 * song order already matches. Returns copies of the local rows whose stored
 * setVideoId differs from the remote one. Only meaningful when both lists have
 * the same size and order (the sync early-return path).
 */
internal fun setVideoIdBackfills(
    localSongs: List<PlaylistSongMap>,
    remoteSetVideoIds: List<String?>,
): List<PlaylistSongMap> {
    if (localSongs.size != remoteSetVideoIds.size) return emptyList()
    return localSongs.indices.mapNotNull { index ->
        val remoteSetVideoId = remoteSetVideoIds[index]
        val local = localSongs[index]
        if (remoteSetVideoId != null && local.setVideoId != remoteSetVideoId) {
            local.copy(setVideoId = remoteSetVideoId)
        } else {
            null
        }
    }
}

/**
 * Maps freshly confirmed remote additions to the local rows that are still missing
 * their setVideoId. Remote setVideoIds already stored locally are discarded, so what
 * remains are the new occurrences no matter where YouTube placed them. Pending rows
 * of the same song are indistinguishable, so a song is only backfilled when the
 * number of confirmed adds, pending local rows and new remote occurrences all agree.
 * Otherwise the rows stay pending and the next sync resolves them. Matching is
 * newest-first (highest position first).
 */
internal fun setVideoIdUpdatesForAddedSongs(
    addedSongIds: Collection<String>,
    remoteSongs: List<SongItem>,
    localSongs: List<PlaylistSongMap>,
): List<PlaylistSongMap> {
    if (addedSongIds.isEmpty() || remoteSongs.isEmpty() || localSongs.isEmpty()) return emptyList()
    val knownSetVideoIds = localSongs.mapNotNull { it.setVideoId }.toSet()
    val remoteById = remoteSongs.groupBy { it.id }
    val updates = mutableListOf<PlaylistSongMap>()
    for ((songId, confirmedCount) in addedSongIds.groupingBy { it }.eachCount()) {
        val newRemoteSetVideoIds = remoteById[songId].orEmpty()
            .mapNotNull { it.setVideoId }
            .filter { it !in knownSetVideoIds }
        val pendingRows = localSongs
            .filter { it.songId == songId && it.setVideoId == null }
            .sortedByDescending { it.position }
        if (newRemoteSetVideoIds.size != confirmedCount || pendingRows.size != confirmedCount) continue
        newRemoteSetVideoIds.asReversed()
            .zip(pendingRows) { remoteSetVideoId, row -> row.copy(setVideoId = remoteSetVideoId) }
            .let(updates::addAll)
    }
    return updates
}

private class SynchronizedSet {
    private val lock = SynchronizedObject()
    private val keys = mutableSetOf<String>()

    fun add(key: String) = synchronized(lock) { keys.add(key) }

    fun remove(key: String) = synchronized(lock) { keys.remove(key) }

    operator fun contains(key: String) = synchronized(lock) { key in keys }
}

/**
 * How a full sync ended. [completed] is false when it was skipped (no account) or stopped by an error;
 * [failedSteps] are the steps that gave up after their retries while the rest went on.
 */
data class FullSyncResult(val completed: Boolean, val failedSteps: List<SyncOperation> = emptyList()) {
    val succeeded: Boolean get() = completed && failedSteps.isEmpty()
}

/** Collects, for the full sync whose coroutine carries it, the steps whose requests failed. */
private class FullSyncFailures : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<FullSyncFailures>
    val steps = mutableListOf<SyncOperation>()
}

class SyncUtils(
    private val context: PlatformContext,
    private val database: MusicDatabase,
    private val connectivityObserver: NetworkConnectivityObserver,
) {
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (throwable !is CancellationException) {
            Logger.e("Sync coroutine exception", throwable)
        }
    }

    private val syncJob = SupervisorJob()
    private val syncScope = CoroutineScope(ioDispatcher + syncJob + exceptionHandler)

    private val syncChannel = Channel<SyncOperation>(Channel.BUFFERED)
    private val syncExecutionMutex = Mutex()
    private val queuedOperationKeys = SynchronizedSet()

    private var lastfmSendLikes = false
    private val fullSyncStepState = MutableStateFlow<SyncOperation?>(null)

    /** The step a running full sync is on; null when none is running. */
    val fullSyncStep: StateFlow<SyncOperation?> = fullSyncStepState.asStateFlow()
    @Volatile private var cachedLastSyncEpoch: Long = 0L
    private val playlistsBeingModified = mutableMapOf<String, Int>()
    private val playlistsBeingModifiedLock = SynchronizedObject()
    private val playlistEditMutex = Mutex()
    private var lastPlaylistEditAtMs = 0L

    companion object {
        private const val MAX_RETRIES = 3
        private const val INITIAL_RETRY_DELAY_MS = 1000L
        private const val DB_OPERATION_DELAY_MS = 50L
        private const val DB_QUERY_BATCH_SIZE = 500
        private const val PLAYLIST_EDIT_THROTTLE_MS = 500L
        private const val SNAPSHOT_LIKED_SONGS = "sync_snapshot_liked_songs"
        private const val SNAPSHOT_LIBRARY_SONGS = "sync_snapshot_library_songs"
        private const val SNAPSHOT_LIKED_ALBUMS = "sync_snapshot_liked_albums"
        private val SYNC_SNAPSHOTS = listOf(SNAPSHOT_LIKED_SONGS, SNAPSHOT_LIBRARY_SONGS, SNAPSHOT_LIKED_ALBUMS)
    }

    // Remote IDs seen by the last complete sync, used to tell remote removals from local-only additions.
    private fun readSyncSnapshot(name: String): Set<String>? =
        runCatching {
            context.readAppFile(name)?.lines()?.filterTo(mutableSetOf()) { it.isNotBlank() }
        }.getOrNull()

    private fun writeSyncSnapshot(name: String, ids: Set<String>) {
        runCatching { context.writeAppFile(name, ids.joinToString("\n")) }
            .onFailure { Logger.w("Failed to write sync snapshot $name", it) }
    }
    private fun markPlaylistModifying(playlistId: String) = synchronized(playlistsBeingModifiedLock) {
        playlistsBeingModified[playlistId] = (playlistsBeingModified[playlistId] ?: 0) + 1
    }

    private fun unmarkPlaylistModifying(playlistId: String) = synchronized(playlistsBeingModifiedLock) {
        val count = playlistsBeingModified[playlistId] ?: return@synchronized
        if (count <= 1) playlistsBeingModified.remove(playlistId) else playlistsBeingModified[playlistId] = count - 1
    }

    private fun isPlaylistBeingModified(playlistId: String): Boolean =
        synchronized(playlistsBeingModifiedLock) { (playlistsBeingModified[playlistId] ?: 0) > 0 }

    // The app's Context.isSyncEnabled(), which also requires a login cookie and a connection.
    private fun isSyncEnabled(): Boolean =
        context.dataStore.get(YtmSyncKey, true) &&
            "SAPISID" in parseCookieString(context.dataStore[InnerTubeCookieKey] ?: "") &&
            connectivityObserver.isCurrentlyConnected()

    private suspend fun findSongIdsWithoutArtists(songIds: Collection<String>): Set<String> =
        songIds
            .chunked(DB_QUERY_BATCH_SIZE)
            .flatMap { database.songIdsWithoutArtists(it) }
            .toSet()

    private suspend fun runQueuedPlaylistEdit(block: suspend () -> Unit) {
        playlistEditMutex.withLock {
            val remainingDelay = PLAYLIST_EDIT_THROTTLE_MS -
                (currentTimeMillis() - lastPlaylistEditAtMs)
            if (remainingDelay > 0) delay(remainingDelay)
            try {
                block()
            } finally {
                lastPlaylistEditAtMs = currentTimeMillis()
            }
        }
    }

    init {
        context.dataStore.data
            .map { it[LastFMUseSendLikes] ?: false }
            .distinctUntilChanged()
            .collectLatest(syncScope) {
                lastfmSendLikes = it
            }

        syncScope.launch {
            val loaded = context.dataStore.get(LastFullSyncKey, 0L)
            cachedLastSyncEpoch = maxOf(cachedLastSyncEpoch, loaded)
        }

        startProcessingQueue()
    }

    private fun startProcessingQueue() {
        syncScope.launch {
            for (operation in syncChannel) {
                try {
                    if (operation.isCoveredByFullSync() && "full" in queuedOperationKeys) {
                        Logger.d("Skipping $operation because a full sync is queued or running")
                    } else {
                        syncExecutionMutex.withLock {
                            processOperation(operation)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.e("Error processing sync operation: $operation", e)
                } finally {
                    operation.coalescingKey()?.let(queuedOperationKeys::remove)
                }
            }
        }
    }

    private fun enqueue(operation: SyncOperation) {
        val key = operation.coalescingKey()
        if (key != null && !queuedOperationKeys.add(key)) {
            Logger.d("Skipping duplicate sync operation: $operation")
            return
        }
        syncScope.launch {
            try {
                syncChannel.send(operation)
            } catch (e: Exception) {
                key?.let(queuedOperationKeys::remove)
                throw e
            }
        }
    }

    private fun SyncOperation.coalescingKey(): String? = when (this) {
        SyncOperation.FullSync -> "full"
        SyncOperation.LikedSongs -> "likedSongs"
        SyncOperation.LibrarySongs -> "librarySongs"
        SyncOperation.UploadedSongs -> "uploadedSongs"
        SyncOperation.LikedAlbums -> "likedAlbums"
        SyncOperation.UploadedAlbums -> "uploadedAlbums"
        SyncOperation.ArtistsSubscriptions -> "artistsSubscriptions"
        SyncOperation.PodcastSubscriptions -> "podcastSubscriptions"
        SyncOperation.EpisodesForLater -> "episodesForLater"
        SyncOperation.SavedPlaylists -> "savedPlaylists"
        SyncOperation.AutoSyncPlaylists -> "autoSyncPlaylists"
        is SyncOperation.SinglePlaylist -> "playlist:$browseId"
        SyncOperation.ClearPodcastData -> "clearPodcastData"
        is SyncOperation.LikeSong,
        is SyncOperation.SubscribeChannel,
        is SyncOperation.SavePodcast,
        is SyncOperation.SaveEpisode,
        -> null
    }

    private fun SyncOperation.isCoveredByFullSync(): Boolean = when (this) {
        SyncOperation.LikedSongs,
        SyncOperation.LibrarySongs,
        SyncOperation.UploadedSongs,
        SyncOperation.LikedAlbums,
        SyncOperation.UploadedAlbums,
        SyncOperation.ArtistsSubscriptions,
        SyncOperation.PodcastSubscriptions,
        SyncOperation.EpisodesForLater,
        SyncOperation.SavedPlaylists,
        SyncOperation.AutoSyncPlaylists,
        is SyncOperation.SinglePlaylist,
        -> true
        else -> false
    }

    private suspend fun processOperation(operation: SyncOperation) {
        when (operation) {
            is SyncOperation.FullSync -> executeFullSync()
            is SyncOperation.LikedSongs -> executeSyncLikedSongs()
            is SyncOperation.LibrarySongs -> executeSyncLibrarySongs()
            is SyncOperation.UploadedSongs -> executeSyncUploadedSongs()
            is SyncOperation.LikedAlbums -> executeSyncLikedAlbums()
            is SyncOperation.UploadedAlbums -> executeSyncUploadedAlbums()
            is SyncOperation.ArtistsSubscriptions -> executeSyncArtistsSubscriptions()
            is SyncOperation.PodcastSubscriptions -> executeSyncPodcastSubscriptions()
            is SyncOperation.EpisodesForLater -> executeSyncEpisodesForLater()
            is SyncOperation.SavedPlaylists -> executeSyncSavedPlaylists()
            is SyncOperation.AutoSyncPlaylists -> executeSyncAutoSyncPlaylists()
            is SyncOperation.SinglePlaylist -> executeSyncPlaylist(operation.browseId, operation.playlistId)
            is SyncOperation.LikeSong -> executeLikeSong(operation.song)
            is SyncOperation.SubscribeChannel -> executeSubscribeChannel(operation.channelId, operation.subscribe)
            is SyncOperation.SavePodcast -> executeSavePodcast(operation.podcastId, operation.save)
            is SyncOperation.SaveEpisode -> executeSaveEpisode(operation.episodeId, operation.save, operation.setVideoId)
            is SyncOperation.ClearPodcastData -> executeClearPodcastData()
        }
    }

    private suspend fun isLoggedIn(): Boolean {
        return try {
            val cookie = context.dataStore.data
                .map { it[InnerTubeCookieKey] }
                .first()
            cookie?.let { "SAPISID" in parseCookieString(it) } ?: false
        } catch (e: Exception) {
            Logger.e("Error checking login status", e)
            false
        }
    }

    private suspend fun <T> withRetry(
        maxRetries: Int = MAX_RETRIES,
        initialDelay: Long = INITIAL_RETRY_DELAY_MS,
        block: suspend () -> Result<T>
    ): Result<Result<T>> {
        var currentDelay = initialDelay
        repeat(maxRetries) { attempt ->
            try {
                val result = block()
                result.getOrThrow()
                return Result.success(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w("Attempt ${attempt + 1}/$maxRetries failed", e)
                if (attempt == maxRetries - 1) {
                    val failures = currentCoroutineContext()[FullSyncFailures]
                    val step = fullSyncStepState.value
                    if (failures != null && step != null && step !in failures.steps) failures.steps += step
                    return Result.failure(e)
                }
                delay(currentDelay)
                currentDelay *= 2
            }
        }
        return Result.failure(Exception("Max retries exceeded"))
    }

    // Public API methods - Queue operations

    fun performFullSync() {
        enqueue(SyncOperation.FullSync)
    }

    suspend fun performFullSyncSuspend(): FullSyncResult {
        if (!isLoggedIn()) {
            Logger.w("Skipping full sync - user not logged in")
            return FullSyncResult(completed = false)
        }
        return syncExecutionMutex.withLock { executeFullSync() }
    }

    fun tryAutoSync() {
        syncScope.launch {
            if (!isLoggedIn()) {
                Logger.d("Skipping auto sync - user not logged in")
                return@launch
            }

            if (!isSyncEnabled() || !connectivityObserver.isCurrentlyConnected()) {
                return@launch
            }

            val lastSync = context.dataStore.get(LastFullSyncKey, 0L)
            val effectiveLastSync = maxOf(lastSync, cachedLastSyncEpoch)
            val currentTime = nowLocalDateTime().toEpochSecondsUtc()
            if (effectiveLastSync > 0 && (currentTime - effectiveLastSync) < SYNC_COOLDOWN) {
                return@launch
            }

            enqueue(SyncOperation.FullSync)
        }
    }

    fun likeSong(s: SongEntity) {
        enqueue(SyncOperation.LikeSong(s))
    }

    fun subscribeChannel(channelId: String, subscribe: Boolean) {
        enqueue(SyncOperation.SubscribeChannel(channelId, subscribe))
    }

    fun savePodcast(podcastId: String, save: Boolean) {
        Logger.d("[PODCAST_TOGGLE] SyncUtils.savePodcast called: podcastId=$podcastId, save=$save")
        enqueue(SyncOperation.SavePodcast(podcastId, save))
    }

    fun saveEpisode(episodeId: String, save: Boolean, setVideoId: String? = null) {
        enqueue(SyncOperation.SaveEpisode(episodeId, save, setVideoId))
    }

    fun syncLikedSongs() {
        enqueue(SyncOperation.LikedSongs)
    }

    fun syncLibrarySongs() {
        enqueue(SyncOperation.LibrarySongs)
    }

    fun syncUploadedSongs() {
        enqueue(SyncOperation.UploadedSongs)
    }

    fun syncLikedAlbums() {
        enqueue(SyncOperation.LikedAlbums)
    }

    fun syncUploadedAlbums() {
        enqueue(SyncOperation.UploadedAlbums)
    }

    fun syncArtistsSubscriptions() {
        enqueue(SyncOperation.ArtistsSubscriptions)
    }

    fun syncSavedPlaylists() {
        enqueue(SyncOperation.SavedPlaylists)
    }

    fun syncAutoSyncPlaylists() {
        enqueue(SyncOperation.AutoSyncPlaylists)
    }

    fun syncPodcastSubscriptions() {
        enqueue(SyncOperation.PodcastSubscriptions)
    }

    fun syncEpisodesForLater() {
        enqueue(SyncOperation.EpisodesForLater)
    }

    fun clearPodcastData() {
        enqueue(SyncOperation.ClearPodcastData)
    }

    // Suspend versions for direct calls

    suspend fun syncLikedSongsSuspend() = syncExecutionMutex.withLock { executeSyncLikedSongs() }
    suspend fun syncUploadedSongsSuspend() = syncExecutionMutex.withLock { executeSyncUploadedSongs() }
    suspend fun syncPodcastSubscriptionsSuspend() = syncExecutionMutex.withLock { executeSyncPodcastSubscriptions() }
    suspend fun syncEpisodesForLaterSuspend() = syncExecutionMutex.withLock { executeSyncEpisodesForLater() }
    suspend fun syncPlaylistSuspend(browseId: String, playlistId: String) =
        syncExecutionMutex.withLock {
            runQueuedPlaylistEdit { executeSyncPlaylist(browseId, playlistId) }
        }

    /** Forgets what the last account's library looked like, so the next account's first sync removes nothing. */
    suspend fun clearSyncSnapshots() = syncExecutionMutex.withLock {
        withContext(ioDispatcher) { SYNC_SNAPSHOTS.forEach { context.deleteAppFile(it) } }
    }

    suspend fun clearAllLibraryData() = syncExecutionMutex.withLock {
        executeClearAllLibraryData()
    }

    private suspend fun executeClearAllLibraryData() = withContext(ioDispatcher) {
        Logger.d("[LOGOUT_CLEAR] Starting complete library data cleanup")
        try {
            SYNC_SNAPSHOTS.forEach { context.deleteAppFile(it) }

            // Clear podcast data first (subscribed podcasts + saved episodes)
            Logger.d("[LOGOUT_CLEAR] Clearing podcast data")
            executeClearPodcastData()

            // Clear history
            Logger.d("[LOGOUT_CLEAR] Clearing listen history and search history")
            database.clearListenHistory()
            database.clearSearchHistory()

            // Clear all tables using Room's transaction layer to ensure proper
            // InvalidationTracker notifications and avoid direct SQLite access
            // that could bypass Room's connection management.
            database.withTransaction {
                // Get all user tables from the database (auto-detect)
                val allTables = getAllUserTables()
                Logger.d("[LOGOUT_CLEAR] Found ${allTables.size} tables: $allTables")

                // Tables to skip (system tables and tables we handle specially)
                val skipTables = setOf(
                    "android_metadata",
                    "room_master_table",
                    "sqlite_sequence",
                    "search_history",  // Already cleared above
                    "listen_history"   // Already cleared above
                )

                // Tables with foreign key references - delete these first (mapping tables)
                val mappingTables = listOf(
                    "playlist_song_map",
                    "song_album_map",
                    "album_artist_map",
                    "related_song_map"
                )

                // Downloaded songs need their normalized artist rows to remain usable offline.
                val retainedDownloadTables = setOf("song", "artist", "song_artist_map")

                // Delete mapping tables first
                Logger.d("[LOGOUT_CLEAR] Deleting mapping tables")
                for (table in mappingTables) {
                    if (table in allTables) {
                        safeDeleteTable(table)
                    }
                }

                // Delete all other tables except song (handled specially to keep downloads)
                Logger.d("[LOGOUT_CLEAR] Deleting remaining tables")
                for (table in allTables) {
                    if (table in skipTables || table in mappingTables || table in retainedDownloadTables) {
                        continue
                    }
                    safeDeleteTable(table)
                }

                // Finally, delete songs but keep downloaded ones
                if ("song" in allTables) {
                    Logger.d("[LOGOUT_CLEAR] Deleting songs (keeping downloaded)")
                    database.deleteSongsNotDownloaded()
                }
                if ("artist" in allTables) {
                    database.clearArtistBookmarks()
                    database.deleteOrphanArtists()
                }
            }


            Logger.d("[LOGOUT_CLEAR] All library data cleared successfully")
        } catch (e: Exception) {
            Logger.e("[LOGOUT_CLEAR] Error clearing library data", e)
            throw e
        }
    }

    private suspend fun getAllUserTables(): List<String> =
        try {
            database.userTableNames()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("[LOGOUT_CLEAR] Error getting table list", e)
            emptyList()
        }

    private suspend fun safeDeleteTable(tableName: String) {
        try {
            database.raw(androidx.room.RoomRawQuery("DELETE FROM $tableName"))
            Logger.d("[LOGOUT_CLEAR] Cleared table: $tableName")
        } catch (e: Exception) {
            Logger.w("[LOGOUT_CLEAR] Table $tableName error: ${e.message}")
        }
    }

    // Private execution methods

    private suspend fun executeFullSync(): FullSyncResult {
        val failures = FullSyncFailures()
        return withContext(ioDispatcher + failures) { runFullSync(failures) }
    }

    private suspend fun runFullSync(failures: FullSyncFailures): FullSyncResult {
        if (!isLoggedIn()) {
            Logger.w("Skipping full sync - user not logged in")
            return FullSyncResult(completed = false)
        }


        try {
            // Sync in sequence to avoid overwhelming the API and database
            fullSyncStepState.value = SyncOperation.LikedSongs
            executeSyncLikedSongs()
            delay(DB_OPERATION_DELAY_MS)

            fullSyncStepState.value = SyncOperation.LibrarySongs
            executeSyncLibrarySongs()
            delay(DB_OPERATION_DELAY_MS)

            fullSyncStepState.value = SyncOperation.UploadedSongs
            executeSyncUploadedSongs()
            delay(DB_OPERATION_DELAY_MS)

            fullSyncStepState.value = SyncOperation.LikedAlbums
            executeSyncLikedAlbums()
            delay(DB_OPERATION_DELAY_MS)

            fullSyncStepState.value = SyncOperation.UploadedAlbums
            executeSyncUploadedAlbums()
            delay(DB_OPERATION_DELAY_MS)

            fullSyncStepState.value = SyncOperation.ArtistsSubscriptions
            executeSyncArtistsSubscriptions()
            delay(DB_OPERATION_DELAY_MS)

            fullSyncStepState.value = SyncOperation.PodcastSubscriptions
            executeSyncPodcastSubscriptions()
            delay(DB_OPERATION_DELAY_MS)

            fullSyncStepState.value = SyncOperation.EpisodesForLater
            executeSyncEpisodesForLater()
            delay(DB_OPERATION_DELAY_MS)

            fullSyncStepState.value = SyncOperation.SavedPlaylists
            executeSyncSavedPlaylists()
            delay(DB_OPERATION_DELAY_MS)

            Logger.d("Full sync completed successfully")
            // Stamped once finished, so that a sync cut short is tried again at the next start.
            val now = nowLocalDateTime().toEpochSecondsUtc()
            cachedLastSyncEpoch = now
            context.safeDataStoreEdit { settings ->
                settings[LastFullSyncKey] = now
            }
            return FullSyncResult(completed = true, failedSteps = failures.steps.toList())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Error during full sync", e)
            // Only in memory: a failed sync is not retried on every screen, but is at the next launch.
            cachedLastSyncEpoch = nowLocalDateTime().toEpochSecondsUtc()
            return FullSyncResult(completed = false, failedSteps = failures.steps.toList())
        } finally {
            fullSyncStepState.value = null
        }
    }

    private suspend fun executeLikeSong(s: SongEntity) = withContext(ioDispatcher) {
        if (!isLoggedIn()) {
            Logger.w("Skipping likeSong - user not logged in")
            return@withContext
        }

        // YouTube cannot like a part of a video.
        if (!isSongInVideo(s.id)) {
            withRetry {
                YouTube.likeVideo(s.id, s.liked)
            }.onFailure { e ->
                Logger.e("Failed to like song on YouTube: ${s.id}", e)
            }
        }

        if (lastfmSendLikes) {
            try {
                val dbSong = database.song(s.id).firstOrNull()
                LastFM.setLoveStatus(
                    artist = dbSong?.artists?.joinToString { a -> a.name } ?: "",
                    track = s.title,
                    love = s.liked
                )
            } catch (e: Exception) {
                Logger.e("Failed to update LastFM love status", e)
            }
        }
    }

    private suspend fun executeSubscribeChannel(channelId: String, subscribe: Boolean) = withContext(ioDispatcher) {
        Logger.d("[CHANNEL_TOGGLE] executeSubscribeChannel called: channelId=$channelId, subscribe=$subscribe")
        if (!isLoggedIn()) {
            Logger.d("[CHANNEL_TOGGLE] Skipping subscribeChannel - user not logged in")
            return@withContext
        }

        Logger.d("[CHANNEL_TOGGLE] User is logged in, calling YouTube.subscribeChannel")
        withRetry {
            YouTube.subscribeChannel(channelId, subscribe)
        }.onSuccess {
            Logger.d("[CHANNEL_TOGGLE] Successfully subscribed/unsubscribed channel: $channelId")
            PodcastRefreshTrigger.triggerRefresh()
        }.onFailure { e ->
            Logger.e("[CHANNEL_TOGGLE] Failed to subscribe/unsubscribe channel: $channelId", e)
        }
    }

    private suspend fun executeSavePodcast(podcastId: String, save: Boolean) = withContext(ioDispatcher) {
        Logger.d("[PODCAST_TOGGLE] executeSavePodcast called: podcastId=$podcastId, save=$save")
        if (!isLoggedIn()) {
            Logger.d("[PODCAST_TOGGLE] Skipping savePodcast - user not logged in")
            return@withContext
        }

        Logger.d("[PODCAST_TOGGLE] User is logged in, calling YouTube.savePodcast")
        withRetry {
            YouTube.savePodcast(podcastId, save)
        }.onSuccess {
            Logger.d("[PODCAST_TOGGLE] Successfully saved/unsaved podcast: $podcastId")
        }.onFailure { e ->
            Logger.e("[PODCAST_TOGGLE] Failed to save/unsave podcast: $podcastId", e)
        }
    }

    private suspend fun executeSaveEpisode(episodeId: String, save: Boolean, setVideoId: String?) = withContext(ioDispatcher) {
        if (!isLoggedIn()) {
            Logger.d("Skipping saveEpisode - user not logged in")
            return@withContext
        }

        if (save) {
            withRetry {
                YouTube.addEpisodeToSavedEpisodes(episodeId)
            }.onFailure { e ->
                Logger.e("Failed to save episode: $episodeId", e)
            }
        } else {
            if (setVideoId != null) {
                withRetry {
                    YouTube.removeEpisodeFromSavedEpisodes(episodeId, setVideoId)
                }.onFailure { e ->
                    Logger.e("Failed to remove episode: $episodeId", e)
                }
            }
        }
    }

    private suspend fun executeSyncLikedSongs() = withContext(ioDispatcher) {
        if (!isLoggedIn()) {
            Logger.w("Skipping syncLikedSongs - user not logged in")
            return@withContext
        }


        withRetry {
            YouTube.playlist("LM").completed()
        }.onSuccess { result ->
            result.onSuccess { page ->
                try {
                    val remoteSongs = page.songs
                    val remoteIds = remoteSongs.map { it.id }.toSet()
                    val advertisedCount = page.playlist.songCountText?.filter { it.isDigit() }?.toIntOrNull()
                    val isComplete = hasCompleteLikedSongsResponse(remoteSongs.size, advertisedCount)
                    val removed =
                        if (isComplete) {
                            idsRemovedRemotely(database.likedSongIds(), readSyncSnapshot(SNAPSHOT_LIKED_SONGS), remoteIds)
                        } else {
                            Logger.w("Liked-song response was incomplete (${remoteSongs.size}/$advertisedCount); skipping remote removals")
                            emptySet()
                        }
                    val songIdsWithoutArtists = findSongIdsWithoutArtists(remoteIds)
                    val now = nowLocalDateTime()

                    database.withTransaction {
                        removed.forEach { id -> songEntity(id)?.let { update(it.copy(liked = false, likedDate = null)) } }
                        remoteSongs.forEachIndexed { index, song ->
                            val dbSong = songEntity(song.id)
                            val timestamp = dbSong?.likedDate ?: now.minusSeconds(index.toLong())
                            val isVideoSong = song.isVideoSong
                            if (dbSong == null) {
                                insert(song.toMediaMetadata()) {
                                    it.copy(liked = true, likedDate = timestamp, isVideo = isVideoSong)
                                }
                            } else {
                                if (song.id in songIdsWithoutArtists) {
                                    insert(song.toMediaMetadata())
                                }
                                if (!dbSong.liked || dbSong.likedDate == null || dbSong.isVideo != isVideoSong) {
                                    update(dbSong.copy(liked = true, likedDate = timestamp, isVideo = isVideoSong))
                                }
                            }
                        }
                    }

                    if (isComplete) writeSyncSnapshot(SNAPSHOT_LIKED_SONGS, remoteIds)
                    Logger.d("Synced ${remoteSongs.size} liked songs, removed ${removed.size}")
                } catch (e: Exception) {
                    Logger.e("Error processing liked songs", e)
                }
            }.onFailure { e ->
                Logger.e("Failed to fetch liked songs from YouTube", e)
            }
        }.onFailure { e ->
            Logger.e("Failed to sync liked songs after retries", e)
        }
    }

    private suspend fun executeSyncLibrarySongs() = withContext(ioDispatcher) {
        if (!isLoggedIn()) {
            Logger.w("Skipping syncLibrarySongs - user not logged in")
            return@withContext
        }


        withRetry {
            YouTube.library("FEmusic_liked_videos").completed()
        }.onSuccess { result ->
            result.onSuccess { page ->
                try {
                    val remoteSongs = page.items.filterIsInstance<SongItem>().reversed()
                    val remoteIds = remoteSongs.map { it.id }.toSet()
                    // An empty page is more likely a failed fetch than an emptied library.
                    val removed =
                        if (remoteIds.isEmpty()) {
                            emptySet()
                        } else {
                            idsRemovedRemotely(database.librarySongEntitiesByNameAsc().map { it.id }, readSyncSnapshot(SNAPSHOT_LIBRARY_SONGS), remoteIds)
                        }
                    val songIdsWithoutArtists = findSongIdsWithoutArtists(remoteIds)
                    val now = nowLocalDateTime()

                    database.withTransaction {
                        removed.forEach { id -> songEntity(id)?.let { update(it.withLibraryMembership(isInLibrary = false)) } }
                        remoteSongs.forEachIndexed { index, song ->
                            val dbSong = songEntity(song.id)
                            val timestamp = now.minusSeconds((remoteSongs.lastIndex - index).toLong())
                            if (dbSong == null) {
                                insert(song.toMediaMetadata()) {
                                    it.withLibraryMembership(isInLibrary = true, addedAt = timestamp)
                                }
                            } else {
                                if (song.id in songIdsWithoutArtists) {
                                    insert(song.toMediaMetadata())
                                }
                                if (dbSong.inLibrary == null) {
                                    update(dbSong.withLibraryMembership(isInLibrary = true, addedAt = timestamp))
                                }
                            }
                        }
                    }

                    if (remoteIds.isNotEmpty()) writeSyncSnapshot(SNAPSHOT_LIBRARY_SONGS, remoteIds)
                    Logger.d("Synced ${remoteSongs.size} library songs, removed ${removed.size}")
                } catch (e: Exception) {
                    Logger.e("Error processing library songs", e)
                }
            }.onFailure { e ->
                Logger.e("Failed to fetch library songs from YouTube", e)
            }
        }.onFailure { e ->
            Logger.e("Failed to sync library songs after retries", e)
        }
    }

    private suspend fun executeSyncUploadedSongs() = withContext(ioDispatcher) {
        if (!isLoggedIn()) {
            Logger.w("Skipping syncUploadedSongs - user not logged in")
            return@withContext
        }


        withRetry {
            // Uploaded songs are in Tab 1 ("Uploads"), not Tab 0 ("Library")
            YouTube.library("FEmusic_library_privately_owned_tracks", tabIndex = 1).completed()
        }.onSuccess { result ->
            result.onSuccess { page ->
                try {
                    val remoteSongs = page.items.filterIsInstance<SongItem>().reversed()
                    val remoteIds = remoteSongs.map { it.id }.toSet()
                    val localSongs = database.uploadedSongEntitiesByNameAsc()
                    val songIdsWithoutArtists = findSongIdsWithoutArtists(remoteIds)

                    // Remove uploaded flag from songs no longer in remote
                    localSongs.filterNot { it.id in remoteIds }.forEach { song ->
                        try {
                            database.update(song.toggleUploaded())
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Logger.e("Failed to update song: ${song.id}", e)
                        }
                    }

                    // Sync remote songs to local database
                    remoteSongs.forEach { song ->
                        try {
                            val dbSong = database.songEntity(song.id)
                            database.withTransaction {
                                if (dbSong == null) {
                                    insert(song.toMediaMetadata()) { it.toggleUploaded() }
                                } else {
                                    if (song.id in songIdsWithoutArtists) {
                                        insert(song.toMediaMetadata())
                                    }
                                    if (!dbSong.isUploaded) {
                                        update(dbSong.copy(isUploaded = true, uploadEntityId = song.uploadEntityId))
                                    } else if (dbSong.uploadEntityId != song.uploadEntityId && song.uploadEntityId != null) {
                                        // Update uploadEntityId if it differs from remote
                                        update(dbSong.copy(uploadEntityId = song.uploadEntityId))
                                    }
                                }
                            }
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Logger.e("Failed to process song: ${song.id}", e)
                        }
                    }

                    Logger.d("Synced ${remoteSongs.size} uploaded songs")
                } catch (e: Exception) {
                    Logger.e("Error processing uploaded songs", e)
                }
            }.onFailure { e ->
                Logger.e("Failed to fetch uploaded songs from YouTube", e)
            }
        }.onFailure { e ->
            Logger.e("Failed to sync uploaded songs after retries", e)
        }
    }

    private suspend fun executeSyncLikedAlbums() = withContext(ioDispatcher) {
        if (!isLoggedIn()) {
            Logger.w("Skipping syncLikedAlbums - user not logged in")
            return@withContext
        }


        withRetry {
            YouTube.library("FEmusic_liked_albums").completed()
        }.onSuccess { result ->
            result.onSuccess { page ->
                try {
                    val remoteAlbums = page.items.filterIsInstance<AlbumItem>().reversed()
                    if (remoteAlbums.isEmpty()) {
                        Logger.w("Liked albums page parsed to zero albums (${page.items.size} items)")
                    }
                    val remoteIds = remoteAlbums.map { it.id }.toSet()
                    if (remoteIds.isNotEmpty()) {
                        val localAlbums = database.likedAlbumEntitiesByNameAsc()
                        val removed = idsRemovedRemotely(localAlbums.map { it.id }, readSyncSnapshot(SNAPSHOT_LIKED_ALBUMS), remoteIds)
                        localAlbums.filter { it.id in removed }.forEach { album ->
                            try {
                                database.update(album.localToggleLike())
                                delay(DB_OPERATION_DELAY_MS)
                            } catch (e: Exception) {
                                Logger.e("Failed to update album: ${album.id}", e)
                            }
                        }
                        writeSyncSnapshot(SNAPSHOT_LIKED_ALBUMS, remoteIds)
                    }

                    remoteAlbums.forEach { album ->
                        try {
                            val dbAlbum = database.albumEntity(album.id)
                            if (dbAlbum == null) {
                                YouTube.album(album.browseId).onSuccess { albumPage ->
                                    database.insert(albumPage)
                                    database.albumEntity(album.id)?.let { newDbAlbum ->
                                        database.update(newDbAlbum.localToggleLike())
                                    }
                                }.onFailure { Logger.e("Failed to fetch liked album: ${album.id}", it) }
                            } else if (dbAlbum.bookmarkedAt == null) {
                                database.update(dbAlbum.localToggleLike())
                            }
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Logger.e("Failed to process album: ${album.id}", e)
                        }
                    }

                    Logger.d("Synced ${remoteAlbums.size} liked albums")
                } catch (e: Exception) {
                    Logger.e("Error processing liked albums", e)
                }
            }.onFailure { e ->
                Logger.e("Failed to fetch liked albums from YouTube", e)
            }
        }.onFailure { e ->
            Logger.e("Failed to sync liked albums after retries", e)
        }
    }

    private suspend fun executeSyncUploadedAlbums() = withContext(ioDispatcher) {
        if (!isLoggedIn()) {
            Logger.w("Skipping syncUploadedAlbums - user not logged in")
            return@withContext
        }


        withRetry {
            YouTube.library("FEmusic_library_privately_owned_releases").completed()
        }.onSuccess { result ->
            result.onSuccess { page ->
                try {
                    val remoteAlbums = page.items.filterIsInstance<AlbumItem>().reversed()
                    val remoteIds = remoteAlbums.map { it.id }.toSet()
                    val localAlbums = database.uploadedAlbumEntitiesByNameAsc()

                    localAlbums.filterNot { it.id in remoteIds }.forEach { album ->
                        try {
                            database.update(album.toggleUploaded())
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Logger.e("Failed to update album: ${album.id}", e)
                        }
                    }

                    remoteAlbums.forEach { album ->
                        try {
                            val dbAlbum = database.albumEntity(album.id)
                            if (dbAlbum == null) {
                                YouTube.album(album.browseId).onSuccess { albumPage ->
                                    database.insert(albumPage)
                                    database.albumEntity(album.id)?.let { newDbAlbum ->
                                        database.update(newDbAlbum.toggleUploaded())
                                    }
                                }.onFailure { reportException(it) }
                            } else if (!dbAlbum.isUploaded) {
                                database.update(dbAlbum.toggleUploaded())
                            }
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Logger.e("Failed to process album: ${album.id}", e)
                        }
                    }

                    Logger.d("Synced ${remoteAlbums.size} uploaded albums")
                } catch (e: Exception) {
                    Logger.e("Error processing uploaded albums", e)
                }
            }.onFailure { e ->
                Logger.e("Failed to fetch uploaded albums from YouTube", e)
            }
        }.onFailure { e ->
            Logger.e("Failed to sync uploaded albums after retries", e)
        }
    }

    private suspend fun executeSyncArtistsSubscriptions() = withContext(ioDispatcher) {
        if (!isLoggedIn()) {
            Logger.w("Skipping syncArtistsSubscriptions - user not logged in")
            return@withContext
        }


        withRetry {
            YouTube.library("FEmusic_library_corpus_artists").completed()
        }.onSuccess { result ->
            result.onSuccess { page ->
                try {
                    val remoteArtists = page.items.filterIsInstance<ArtistItem>()
                    val remoteIds = remoteArtists.map { it.id }.toSet()
                    val localArtists = database.bookmarkedArtistEntitiesByNameAsc()

                    localArtists.filterNot { it.id in remoteIds }.forEach { artist ->
                        try {
                            database.update(artist.localToggleLike())
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Logger.e("Failed to update artist: ${artist.id}", e)
                        }
                    }

                    remoteArtists.forEach { artist ->
                        try {
                            val dbArtist = database.artistEntity(artist.id)
                            val channelId = artist.channelId ?: artist.id.takeIf { it.startsWith("UC") }

                            database.withTransaction {
                                if (dbArtist == null) {
                                    insert(
                                        ArtistEntity(
                                            id = artist.id,
                                            name = ArtistNameAliases.resolve(artist.id, artist.title),
                                            thumbnailUrl = artist.thumbnail,
                                            channelId = channelId,
                                            bookmarkedAt = nowLocalDateTime()
                                        )
                                    )
                                } else {
                                    val existing = dbArtist
                                    val needsChannelIdUpdate = existing.channelId == null && channelId != null
                                    val resolvedName = ArtistNameAliases.resolve(existing.id, artist.title)
                                    if (existing.bookmarkedAt == null || needsChannelIdUpdate ||
                                        existing.name != resolvedName || existing.thumbnailUrl != artist.thumbnail) {
                                        update(
                                            existing.copy(
                                                name = resolvedName,
                                                thumbnailUrl = artist.thumbnail,
                                                channelId = channelId ?: existing.channelId,
                                                bookmarkedAt = existing.bookmarkedAt ?: nowLocalDateTime(),
                                                lastUpdateTime = nowLocalDateTime()
                                            )
                                        )
                                    }
                                }
                            }
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Logger.e("Failed to process artist: ${artist.id}", e)
                        }
                    }

                    Logger.d("Synced ${remoteArtists.size} artist subscriptions")
                } catch (e: Exception) {
                    Logger.e("Error processing artist subscriptions", e)
                }
            }.onFailure { e ->
                Logger.e("Failed to fetch artist subscriptions from YouTube", e)
            }
        }.onFailure { e ->
            Logger.e("Failed to sync artist subscriptions after retries", e)
        }
    }

    private suspend fun executeSyncPodcastSubscriptions() = withContext(ioDispatcher) {
        Logger.d("[PODCAST_SYNC] executeSyncPodcastSubscriptions() started")
        if (!isLoggedIn()) {
            Logger.w("[PODCAST_SYNC] Skipping syncPodcastSubscriptions - user not logged in")
            return@withContext
        }
        Logger.d("[PODCAST_SYNC] User is logged in, proceeding with sync")

        val allRemoteIds = mutableSetOf<String>()
        var fetchedSavedShows = false
        var fetchedSubscribedChannels = false

        // Sync saved podcast shows (most common - saved via likePlaylist)
        withRetry {
            Logger.d("[PODCAST_SYNC] Calling YouTube.savedPodcastShows()")
            YouTube.savedPodcastShows()
        }.onSuccess { result ->
            Logger.d("[PODCAST_SYNC] savedPodcastShows succeeded, result isSuccess=${result.isSuccess}")
            result.onSuccess { remotePodcasts ->
                fetchedSavedShows = true
                allRemoteIds.addAll(remotePodcasts.map { it.id })
                try {
                    Logger.d("[PODCAST_SYNC] Fetched ${remotePodcasts.size} saved podcast shows")

                    remotePodcasts.forEachIndexed { index, podcast ->
                        Logger.d("[PODCAST_SYNC] Remote podcast $index: id=${podcast.id}, title=${podcast.title}, author=${podcast.author?.name}")
                    }

                    // Server-first: YouTube Music is the source of truth
                    // Add/update podcasts from remote
                    remotePodcasts.forEach { podcast ->
                        try {
                            val dbPodcast = database.podcast(podcast.id).firstOrNull()
                            Logger.d("[PODCAST_SYNC] Processing remote podcast ${podcast.id}: exists in db=${dbPodcast != null}, isSubscribed=${dbPodcast?.bookmarkedAt != null}")

                            database.withTransaction {
                                if (dbPodcast == null) {
                                    // Only add truly new podcasts from server
                                    Logger.d("[PODCAST_SYNC] Inserting new podcast: ${podcast.id}")
                                    insert(
                                        PodcastEntity(
                                            id = podcast.id,
                                            title = podcast.title,
                                            author = podcast.author?.name,
                                            thumbnailUrl = podcast.thumbnail,
                                            channelId = podcast.channelId ?: podcast.author?.id,
                                            bookmarkedAt = nowLocalDateTime(),
                                        )
                                    )
                                } else if (dbPodcast.bookmarkedAt != null) {
                                    // Update metadata for already-saved podcasts, but don't re-bookmark
                                    // ones that user has removed locally (respect local state)
                                    Logger.d("[PODCAST_SYNC] Updating metadata for saved podcast: ${podcast.id}")
                                    update(
                                        dbPodcast.copy(
                                            title = podcast.title,
                                            author = podcast.author?.name,
                                            thumbnailUrl = podcast.thumbnail,
                                            channelId = podcast.channelId ?: podcast.author?.id ?: dbPodcast.channelId,
                                            lastUpdateTime = nowLocalDateTime(),
                                        )
                                    )
                                } else {
                                    // Podcast exists locally but is unbookmarked - user removed it
                                    // Don't re-add; the server removal is likely still pending
                                    Logger.d("[PODCAST_SYNC] Skipping unbookmarked podcast: ${podcast.id}")
                                }
                            }
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Logger.e("[PODCAST_SYNC] Failed to process podcast: ${podcast.id}", e)
                        }
                    }

                    Logger.d("[PODCAST_SYNC] Synced ${remotePodcasts.size} saved podcast shows successfully")
                } catch (e: Exception) {
                    Logger.e("[PODCAST_SYNC] Error processing saved podcast shows", e)
                }
            }.onFailure { e ->
                Logger.e("[PODCAST_SYNC] Failed to fetch saved podcast shows from YouTube", e)
            }
        }.onFailure { e ->
            Logger.e("[PODCAST_SYNC] Failed to sync saved podcast shows after retries", e)
        }

        // Also sync subscribed podcast channels (subscribed via subscribeChannel API)
        withRetry {
            Logger.d("[PODCAST_SYNC] Calling YouTube.libraryPodcastChannels()")
            YouTube.libraryPodcastChannels()
        }.onSuccess { result ->
            Logger.d("[PODCAST_SYNC] libraryPodcastChannels succeeded, result isSuccess=${result.isSuccess}")
            result.onSuccess { page ->
                try {
                    val remotePodcasts = page.items.filterIsInstance<PodcastItem>()
                    fetchedSubscribedChannels = true
                    allRemoteIds.addAll(remotePodcasts.map { it.id })
                    Logger.d("[PODCAST_SYNC] Fetched ${remotePodcasts.size} subscribed podcast channels")

                    // Add/update podcasts from remote channels
                    remotePodcasts.forEach { podcast ->
                        try {
                            val dbPodcast = database.podcast(podcast.id).firstOrNull()
                            Logger.d("[PODCAST_SYNC] Processing subscribed channel ${podcast.id}: exists in db=${dbPodcast != null}")

                            database.withTransaction {
                                if (dbPodcast == null) {
                                    // Only add truly new podcasts from server
                                    Logger.d("[PODCAST_SYNC] Inserting new subscribed channel: ${podcast.id}")
                                    insert(
                                        PodcastEntity(
                                            id = podcast.id,
                                            title = podcast.title,
                                            author = podcast.author?.name,
                                            thumbnailUrl = podcast.thumbnail,
                                            channelId = podcast.channelId ?: podcast.author?.id,
                                            bookmarkedAt = nowLocalDateTime(),
                                        )
                                    )
                                } else if (dbPodcast.bookmarkedAt != null) {
                                    // Update metadata for already-saved podcasts
                                    Logger.d("[PODCAST_SYNC] Updating metadata for subscribed channel: ${podcast.id}")
                                    update(
                                        dbPodcast.copy(
                                            title = podcast.title,
                                            author = podcast.author?.name,
                                            thumbnailUrl = podcast.thumbnail,
                                            channelId = podcast.channelId ?: podcast.author?.id ?: dbPodcast.channelId,
                                            lastUpdateTime = nowLocalDateTime(),
                                        )
                                    )
                                } else {
                                    // Podcast exists locally but is unbookmarked - don't re-add
                                    Logger.d("[PODCAST_SYNC] Skipping unbookmarked channel: ${podcast.id}")
                                }
                            }
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Logger.e("[PODCAST_SYNC] Failed to process subscribed channel: ${podcast.id}", e)
                        }
                    }

                    Logger.d("[PODCAST_SYNC] Synced ${remotePodcasts.size} subscribed podcast channels successfully")
                } catch (e: Exception) {
                    Logger.e("[PODCAST_SYNC] Error processing subscribed podcast channels", e)
                }
            }.onFailure { e ->
                Logger.e("[PODCAST_SYNC] Failed to fetch subscribed podcast channels from YouTube", e)
            }
        }.onFailure { e ->
            Logger.e("[PODCAST_SYNC] Failed to sync subscribed podcast channels after retries", e)
        }

        // Cleanup: Remove local podcasts that are no longer subscribed on YouTube Music
        try {
            if (fetchedSavedShows && fetchedSubscribedChannels) {
                val localPodcasts = database.subscribedPodcasts().first()
                val localOnlyPodcasts = localPodcasts.filterNot { it.id in allRemoteIds }
                Logger.d("[PODCAST_SYNC] Cleanup: removing ${localOnlyPodcasts.size} podcasts not on YTM")

                localOnlyPodcasts.forEach { podcast ->
                    try {
                        // Remove subscription (set bookmarkedAt to null)
                        database.withTransaction {
                            update(podcast.copy(bookmarkedAt = null))
                        }
                        Logger.d("[PODCAST_SYNC] Unsubscribed from local podcast: ${podcast.id}")
                    } catch (e: Exception) {
                        Logger.e("[PODCAST_SYNC] Failed to cleanup podcast: ${podcast.id}", e)
                    }
                }
            }
        } catch (e: Exception) {
            Logger.e("[PODCAST_SYNC] Error during cleanup", e)
        }
    }

    private suspend fun executeSyncEpisodesForLater() = withContext(ioDispatcher) {
        Logger.d("[EPISODES_SYNC] executeSyncEpisodesForLater() started")
        if (!isLoggedIn()) {
            Logger.w("[EPISODES_SYNC] Skipping syncEpisodesForLater - user not logged in")
            return@withContext
        }
        Logger.d("[EPISODES_SYNC] User is logged in, proceeding with sync")


        withRetry {
            Logger.d("[EPISODES_SYNC] Calling YouTube.episodesForLater() (VLSE playlist)")
            YouTube.episodesForLater()
        }.onSuccess { result ->
            result.onSuccess { remoteEpisodes ->
                try {
                    Logger.d("[EPISODES_SYNC] Fetched ${remoteEpisodes.size} episodes from VLSE playlist")
                    val remoteIds = remoteEpisodes.map { it.id }.toSet()

                    // Get local episodes that are saved (for cleanup later)
                    val localSavedEpisodes = database.savedEpisodeEntitiesByCreateDateAsc()
                    Logger.d("[EPISODES_SYNC] Local saved episodes: ${localSavedEpisodes.size}")

                    // Server-first: YouTube Music is the source of truth
                    // Sync remote episodes to local database
                    remoteEpisodes.forEach { episode ->
                        try {
                            val dbSong = database.songEntity(episode.id)
                            Logger.d("[EPISODES_SYNC] Processing remote episode ${episode.id}: exists in db=${dbSong != null}")

                            database.withTransaction {
                                if (dbSong == null) {
                                    Logger.d("[EPISODES_SYNC] Inserting new episode: ${episode.id}")
                                    val mediaMetadata = episode.toMediaMetadata()
                                    insert(mediaMetadata.toSongEntity().copy(
                                        inLibrary = nowLocalDateTime(),
                                        isEpisode = true
                                    ))
                                    // Insert artists
                                    mediaMetadata.artists.forEach { artist ->
                                        artist.id?.let { artistId ->
                                            insert(
                                                ArtistEntity(
                                                    id = artistId,
                                                    name = artist.name,
                                                )
                                            )
                                        }
                                    }
                                } else if (!dbSong.isEpisode || dbSong.inLibrary == null) {
                                    Logger.d("[EPISODES_SYNC] Updating existing song to episode in library: ${episode.id}")
                                    update(
                                        dbSong.copy(
                                            isEpisode = true,
                                            inLibrary = dbSong.inLibrary ?: nowLocalDateTime(),
                                            libraryAddToken = episode.libraryAddToken ?: dbSong.libraryAddToken,
                                            libraryRemoveToken = episode.libraryRemoveToken ?: dbSong.libraryRemoveToken,
                                        )
                                    )
                                } else {
                                    // Update tokens if we got new ones
                                    if (episode.libraryAddToken != null || episode.libraryRemoveToken != null) {
                                        update(
                                            dbSong.copy(
                                                libraryAddToken = episode.libraryAddToken ?: dbSong.libraryAddToken,
                                                libraryRemoveToken = episode.libraryRemoveToken ?: dbSong.libraryRemoveToken,
                                            )
                                        )
                                    }
                                    Logger.d("[EPISODES_SYNC] Episode already in library: ${episode.id}")
                                }
                                // Store setVideoId for removal capability
                                episode.setVideoId?.let { svid ->
                                    Logger.d("[EPISODES_SYNC] Storing setVideoId for ${episode.id}: $svid")
                                    insert(SetVideoIdEntity(videoId = episode.id, setVideoId = svid))
                                }
                            }
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Logger.e("[EPISODES_SYNC] Failed to process episode: ${episode.id}", e)
                        }
                    }

                    // Cleanup: Remove local episodes that are no longer in Episodes for Later
                    val localToRemove = localSavedEpisodes.filterNot { it.id in remoteIds }
                    Logger.d("[EPISODES_SYNC] Cleanup: removing ${localToRemove.size} episodes not in VLSE")
                    localToRemove.forEach { song ->
                        try {
                            database.withTransaction {
                                update(song.copy(inLibrary = null))
                            }
                            Logger.d("[EPISODES_SYNC] Removed episode from library: ${song.id}")
                        } catch (e: Exception) {
                            Logger.e("[EPISODES_SYNC] Failed to cleanup episode: ${song.id}", e)
                        }
                    }

                    Logger.d("[EPISODES_SYNC] Synced ${remoteEpisodes.size} episodes successfully")
                } catch (e: Exception) {
                    Logger.e("[EPISODES_SYNC] Error processing episodes", e)
                }
            }.onFailure { e ->
                Logger.e("[EPISODES_SYNC] Failed to fetch episodes from YouTube", e)
            }
        }.onFailure { e ->
            Logger.e("[EPISODES_SYNC] Failed to sync episodes after retries", e)
        }
    }

    private suspend fun executeSyncSavedPlaylists() = withContext(ioDispatcher) {
        if (!isLoggedIn()) {
            Logger.w("Skipping syncSavedPlaylists - user not logged in")
            return@withContext
        }


        withRetry {
            YouTube.library("FEmusic_liked_playlists").completed()
        }.onSuccess { result ->
            result.onSuccess { page ->
                try {
                    val remotePlaylists = page.items.filterIsInstance<PlaylistItem>()
                        .filterNot { it.id == "LM" || it.id == "SE" }
                        .reversed()
                        .distinctBy { it.id }
                    val remoteIds = remotePlaylists.map { it.id }.toSet()

                    executeCleanupDuplicatePlaylists()

                    val localPlaylists = database.playlistEntitiesByNameAsc().toMutableList()
                    // Only saved ones are unsaved: toggling an already unsaved playlist would save it again.
                    localPlaylists.filterNot { it.browseId in remoteIds }
                        .filterNot { it.browseId == null }
                        .filter { it.bookmarkedAt != null }
                        .forEach { playlist ->
                            try {
                                database.update(playlist.localToggleLike())
                                delay(DB_OPERATION_DELAY_MS)
                            } catch (e: Exception) {
                                Logger.e("Failed to update playlist: ${playlist.id}", e)
                            }
                        }

                    for (playlist in remotePlaylists) {
                        try {
                            var playlistEntity = localPlaylists.find { it.browseId == playlist.id }

                            if (playlistEntity == null) {
                                playlistEntity = PlaylistEntity(
                                    name = playlist.title,
                                    browseId = playlist.id,
                                    thumbnailUrl = playlist.thumbnail,
                                    isEditable = playlist.isEditable,
                                    bookmarkedAt = nowLocalDateTime(),
                                    remoteSongCount = playlist.songCountText?.let {
                                        Regex("""\d+""").find(it)?.value?.toIntOrNull()
                                    },
                                    playEndpointParams = playlist.playEndpoint?.params,
                                    shuffleEndpointParams = playlist.shuffleEndpoint?.params,
                                    radioEndpointParams = playlist.radioEndpoint?.params
                                )
                                database.insert(playlistEntity)
                                localPlaylists.add(playlistEntity)
                                Logger.d("syncSavedPlaylists: Created new playlist ${playlist.title} (${playlist.id})")
                            } else {
                                database.update(playlistEntity, playlist)
                                Logger.d("syncSavedPlaylists: Updated existing playlist ${playlist.title} (${playlist.id})")
                            }

                            if (!isPlaylistBeingModified(playlistEntity.id)) {
                                executeSyncPlaylist(playlist.id, playlistEntity.id)
                                delay(DB_OPERATION_DELAY_MS)
                            } else {
                                Logger.d("Skipping playlist ${playlist.title} — remove in progress")
                            }
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Logger.e("Failed to sync playlist ${playlist.title}", e)
                        }
                    }

                    Logger.d("Synced ${remotePlaylists.size} saved playlists")
                } catch (e: Exception) {
                    Logger.e("Error processing saved playlists", e)
                }
            }.onFailure { e ->
                Logger.e("syncSavedPlaylists: Failed to fetch playlists from YouTube", e)
            }
        }.onFailure { e ->
            Logger.e("Failed to sync saved playlists after retries", e)
        }
    }

    private suspend fun executeSyncAutoSyncPlaylists() = withContext(ioDispatcher) {
        if (!isLoggedIn()) {
            Logger.w("Skipping syncAutoSyncPlaylists - user not logged in")
            return@withContext
        }

        try {
            val autoSyncPlaylists = database.playlistEntitiesByNameAsc()
                .filter { it.isAutoSync && it.browseId != null }

            Logger.d("syncAutoSyncPlaylists: Found ${autoSyncPlaylists.size} playlists to sync")

            autoSyncPlaylists.forEach { playlist ->
                // Skip playlists with a pending remove operation
                if (isPlaylistBeingModified(playlist.id)) {
                    Logger.d("Skipping playlist ${playlist.name} — remove in progress")
                    return@forEach
                }
                try {
                    executeSyncPlaylist(playlist.browseId!!, playlist.id)
                    delay(DB_OPERATION_DELAY_MS)
                } catch (e: Exception) {
                    Logger.e("Failed to sync playlist ${playlist.name}", e)
                }
            }
        } catch (e: Exception) {
            Logger.e("Error syncing auto-sync playlists", e)
        }
    }

    private suspend fun executeSyncPlaylist(browseId: String, playlistId: String) = withContext(ioDispatcher) {
        Logger.d("syncPlaylist: Starting sync for browseId=$browseId, playlistId=$playlistId")

        withRetry {
            YouTube.playlist(browseId).completed()
        }.onSuccess { result ->
            result.onSuccess { page ->
                try {
                    val songs = page.songs.map(SongItem::toMediaMetadata)
                    Logger.d("syncPlaylist: Fetched ${songs.size} songs from remote")

                    if (songs.isEmpty() && !isGenuineEmptyPlaylist(page)) {
                        Logger.w("syncPlaylist: Empty fetch but remote advertises songs, skipping sync")
                        return@onSuccess
                    }

                    val remoteIds = songs.map { it.id }
                    val localSongs = database.playlistSongMaps(playlistId, from = 0)
                    val localIds = localSongs.map { it.songId }
                    val songIdsWithoutArtists = database.playlistSongIdsWithoutArtists(playlistId).toSet()

                    if (remoteIds == localIds) {
                        val metadataRepairs = songs.filter {
                            it.id in songIdsWithoutArtists && it.artists.isNotEmpty()
                        }
                        // A locally added song keeps a null setVideoId until a full rewrite
                        // persists the remote one. Backfill it here so a later remote deletion
                        // is not mistaken for a pending local addition.
                        val setVideoIdRepairs = setVideoIdBackfills(localSongs, songs.map { it.setVideoId })
                        if (metadataRepairs.isNotEmpty() || setVideoIdRepairs.isNotEmpty()) {
                            database.withTransaction {
                                metadataRepairs.forEach { insert(it) }
                                setVideoIdRepairs.forEach { database.update(it) }
                            }
                        }
                        Logger.d("syncPlaylist: Local and remote are in sync, backfilled ${setVideoIdRepairs.size} setVideoIds")
                        return@onSuccess
                    }

                    Logger.d("syncPlaylist: Updating local playlist (remote: ${remoteIds.size}, local: ${localIds.size})")

                    val localIdSet = localIds.toSet()
                    val metadataInserts = songs.filter {
                        it.id !in localIdSet || it.id in songIdsWithoutArtists
                    }
                    val preservedSongs = preservedLocalSongs(localSongs, remoteIds, songs.map { it.setVideoId })

                    database.withTransaction {
                        database.clearPlaylist(playlistId)
                        metadataInserts.forEach { database.insert(it) }

                        val playlistEntity = database.playlistBlocking(playlistId)
                        if (playlistEntity != null) {
                            database.addSongsToPlaylist(
                                playlistEntity,
                                songs.map { it.id to it.setVideoId }
                            )
                        }
                        preservedSongs.forEachIndexed { index, song ->
                            database.insert(
                                song.copy(
                                    id = 0,
                                    position = songs.size + index,
                                )
                            )
                        }
                    }
                    Logger.d("syncPlaylist: Successfully synced playlist")
                } catch (e: Exception) {
                    Logger.e("Error processing playlist sync", e)
                }
            }.onFailure { e ->
                Logger.e("syncPlaylist: Failed to fetch playlist from YouTube", e)
            }
        }.onFailure { e ->
            Logger.e("syncPlaylist: Failed after retries", e)
        }
    }

    private suspend fun executeCleanupDuplicatePlaylists() = withContext(ioDispatcher) {
        try {
            val allPlaylists = database.playlistEntitiesByNameAsc()
            val browseIdGroups = allPlaylists
                .filter { it.browseId != null }
                .groupBy { it.browseId }

            for ((browseId, playlists) in browseIdGroups) {
                if (playlists.size > 1) {
                    Logger.w("Found ${playlists.size} duplicate playlists for browseId: $browseId")
                    val toKeep = playlists.maxByOrNull { it.remoteSongCount ?: 0 } ?: playlists.first()

                    playlists.filter { it.id != toKeep.id }.forEach { duplicate ->
                        try {
                            Logger.d("Removing duplicate playlist: ${duplicate.name} (${duplicate.id})")
                            database.clearPlaylist(duplicate.id)
                            database.delete(duplicate)
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            Logger.e("Failed to remove duplicate playlist: ${duplicate.id}", e)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Logger.e("Error cleaning up duplicate playlists", e)
        }
    }

    private suspend fun executeClearPodcastData() = withContext(ioDispatcher) {
        Logger.d("[PODCAST_CLEAR] Starting podcast data cleanup")

        try {
            // Read data FIRST, outside any transaction. Room Flows must be collected outside
            // withTransaction to avoid deadlocks (Room's InvalidationTracker may block on
            // the transaction executor when collecting a DAO Flow inside a transaction).
            val subscribedPodcasts = database.subscribedPodcasts().first()
            val allEpisodes = database.podcastEpisodesByCreateDateAsc().first()
            val savedEpisodes = allEpisodes.filter { it.song.inLibrary != null }

            Logger.d("[PODCAST_CLEAR] Clearing ${subscribedPodcasts.size} subscribed podcasts " +
                    "and ${savedEpisodes.size} saved episodes")

            // Now perform the writes in a transaction for atomicity
            database.withTransaction {
                subscribedPodcasts.forEach { podcast ->
                    database.update(podcast.copy(bookmarkedAt = null))
                }
                savedEpisodes.forEach { song ->
                    database.update(song.song.copy(inLibrary = null))
                }
            }

            Logger.d("[PODCAST_CLEAR] Podcast data cleared successfully")
        } catch (e: Exception) {
            Logger.e("[PODCAST_CLEAR] Error during cleanup", e)
        }
    }

    fun createPlaylist(
        playlist: PlaylistEntity,
        syncWithYouTube: Boolean,
        onCreated: ((String, Boolean) -> Unit)? = null,
    ) {
        syncScope.launch {
            val browseId = if (syncWithYouTube) {
                runCatching { YouTube.createPlaylist(playlist.name) }
                    .onFailure { Logger.e("Failed to create playlist ${playlist.name} on YouTube", it) }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
            } else {
                null
            }
            val createdPlaylist = playlist.copy(
                browseId = browseId,
                isAutoSync = syncWithYouTube && browseId != null,
            )
            database.insert(createdPlaylist)
            withContext(Dispatchers.Main) {
                onCreated?.invoke(createdPlaylist.id, browseId != null)
            }
        }
    }

    fun scheduleAddToPlaylist(
        browseId: String,
        playlistId: String,
        songIds: List<String>,
    ) {
        // Songs inside videos stay on this device: the sync keeps rows YouTube never had.
        val youTubeSongs = songIds.filterNot(::isSongInVideo)
        if (youTubeSongs.isEmpty()) return
        markPlaylistModifying(playlistId)
        syncScope.launch {
            try {
                val confirmed = mutableListOf<String>()
                youTubeSongs.forEach { songId ->
                    try {
                        runQueuedPlaylistEdit {
                            YouTube.addToPlaylist(browseId, songId).getOrThrow()
                        }
                        confirmed.add(songId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logger.e("Failed to add song $songId to playlist $browseId", e)
                    }
                }
                backfillAddedSetVideoIds(browseId, playlistId, confirmed)
            } finally {
                unmarkPlaylistModifying(playlistId)
            }
        }
    }

    private suspend fun backfillAddedSetVideoIds(
        browseId: String,
        playlistId: String,
        confirmedSongIds: List<String>,
    ) {
        if (confirmedSongIds.isEmpty()) return
        // The add response is not parsed today, so read the playlist back. A row left with a
        // null setVideoId would otherwise be mistaken for a pending local addition and
        // survive a later remote deletion.
        runCatching {
            YouTube.playlist(browseId).completed().getOrThrow()
        }.onSuccess { page ->
            try {
                val localSongs = database.playlistSongMaps(playlistId, from = 0)
                val updates = setVideoIdUpdatesForAddedSongs(confirmedSongIds, page.songs, localSongs)
                if (updates.isNotEmpty()) {
                    database.withTransaction {
                        updates.forEach { database.update(it) }
                    }
                    Logger.d("backfillAddedSetVideoIds: Stored ${updates.size} setVideoIds for playlist $playlistId")
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Logger.e("backfillAddedSetVideoIds: Failed to store setVideoIds for playlist $playlistId", e)
            }
        }.onFailure { e ->
            Logger.w("backfillAddedSetVideoIds: Could not fetch playlist $browseId to store setVideoIds: ${e.message}")
        }
    }

    fun scheduleRemoveFromPlaylist(
        browseId: String,
        songId: String,
        playlistId: String,
        getSetVideoId: suspend () -> String?
    ) {
        if (isSongInVideo(songId)) return
        markPlaylistModifying(playlistId)
        syncScope.launch {
            try {
                runQueuedPlaylistEdit {
                    var setVideoId = getSetVideoId()

                    if (setVideoId == null) {
                        Logger.w("scheduleRemoveFromPlaylist: setVideoId not in DB, fetching from YouTube")
                        for (attempt in 0 until 3) {
                            setVideoId = runCatching {
                                YouTube.playlist(browseId).completed().getOrThrow()
                                    .songs.lastOrNull { it.id == songId }?.setVideoId
                            }.getOrNull()
                            if (setVideoId != null) break
                            if (attempt < 2) delay(2_000L)
                        }
                    }

                    if (setVideoId == null) {
                        Logger.w("scheduleRemoveFromPlaylist: setVideoId not found on YouTube, skipping remove for songId=$songId")
                        return@runQueuedPlaylistEdit
                    }

                    YouTube.removeFromPlaylist(browseId, songId, setVideoId).getOrThrow()
                }
                delay(3_000L)
            } catch (e: Exception) {
                Logger.e("Failed to remove song $songId from playlist $browseId", e)
            } finally {
                unmarkPlaylistModifying(playlistId)
            }
        }
    }

}
