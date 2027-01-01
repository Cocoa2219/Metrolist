@file:OptIn(FlowPreview::class)

package com.metrolist.music.ios

import co.touchlab.kermit.Logger
import com.metrolist.music.constants.AutoDownloadOnLikeKey
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.models.youTubeId
import com.metrolist.music.playback.DownloadState
import com.metrolist.music.playback.IosPlayer
import com.metrolist.music.playback.toMediaMetadata
import com.metrolist.music.utils.dataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

// Downloads for offline playback.

private val scope =
    CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
            CoroutineExceptionHandler { _, e -> Logger.e(e, "Downloads") { "A download action failed" } },
    )

private val repository get() = SharedDependencies.downloads

/** The state of every song that is downloaded or on its way, by song id; a song that is not in it is not downloaded. */
fun downloadStates(): Flow<Map<String, DownloadState>> =
    flow { emitAll(repository.states) }
        .catch {
            Logger.e(it, "Downloads") { "The downloads could not be read" }
            emit(emptyMap())
        }

/** The albums and library playlists whose every song is downloaded, by id. */
fun downloadedCollectionIds(): Flow<List<String>> =
    flow { emitAll(SharedDependencies.database.fullyDownloadedCollectionIds()) }
        // The query runs again on every write to the songs; a bulk download writes once per song.
        .debounce(1000L)
        .distinctUntilChanged()
        .catch {
            Logger.e(it, "Downloads") { "The downloaded albums and playlists could not be read" }
            emit(emptyList())
        }

/** Downloads the songs [items] stand for: an album or a playlist is all of its tracks. */
fun download(items: List<Item>) {
    scope.launch {
        items.forEach { item ->
            // One item whose songs cannot be fetched must not cost the others theirs.
            val tracks =
                try {
                    tracksOf(item)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Logger.w(e, "Downloads") { "The songs of ${item.id} could not be fetched for download" }
                    emptyList()
                }
            // A song inside a video plays from the download of the video.
            tracks.filter { it.kind == ItemKind.SONG }.map { IosPlayer.videoOf(trackOf(it)).toMediaMetadata() }.distinctBy { it.id }.forEach { repository.download(it) }
        }
    }
}

/** Deletes a downloaded song's file, or stops its download. */
fun removeDownload(id: String) {
    scope.launch { repository.remove(youTubeId(id)) }
}

fun removeAllDownloads() {
    scope.launch { repository.removeAll() }
}

/** What the downloaded songs take on disk. */
fun downloadsSizeBytes(): Long =
    try {
        repository.sizeBytes()
    } catch (e: Throwable) {
        Logger.e(e, "Downloads") { "The downloads could not be measured" }
        0L
    }

/** As MusicService.toggleLike: a song that has just been liked is downloaded when the setting asks for it. */
internal fun autoDownloadLiked(song: SongEntity) {
    if (!song.liked) return
    scope.launch {
        if (PlatformContext.INSTANCE.dataStore.data.first()[AutoDownloadOnLikeKey] == true) repository.download(youTubeId(song.id))
    }
}
