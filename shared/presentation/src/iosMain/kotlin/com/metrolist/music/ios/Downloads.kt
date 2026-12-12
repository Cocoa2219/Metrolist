package com.metrolist.music.ios

import co.touchlab.kermit.Logger
import com.metrolist.music.constants.AutoDownloadOnLikeKey
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.playback.DownloadState
import com.metrolist.music.utils.dataStore
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

// Downloads for offline playback. With SampleMode on nothing is stored: previews are not downloads.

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

/** Downloads the songs [items] stand for: an album or a playlist is all of its tracks. */
fun download(items: List<Item>) {
    if (sampleMode) return
    scope.launch {
        items.forEach { item ->
            tracksOf(item).filter { it.kind == ItemKind.SONG }.forEach { repository.download(it.toMediaMetadata()) }
        }
    }
}

/** Deletes a downloaded song's file, or stops its download. */
fun removeDownload(id: String) {
    if (sampleMode) return
    scope.launch { repository.remove(id) }
}

fun removeAllDownloads() {
    if (sampleMode) return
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
        if (PlatformContext.INSTANCE.dataStore.data.first()[AutoDownloadOnLikeKey] == true) repository.download(song.id)
    }
}
