package com.metrolist.music.playback

import co.touchlab.kermit.Logger
import com.metrolist.music.constants.AudioQuality
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.appSupportDirectory
import com.metrolist.music.core.nowLocalDateTime
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.extensions.toEnum
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.utils.NetworkConnectivityObserver
import com.metrolist.music.utils.dataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSize
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey

private const val TAG = "IosDownloadRepository"
private const val EXTENSION = ".m4a"

// The id becomes a file name.
private val SAFE_ID = Regex("[A-Za-z0-9_-]+")

private fun downloadsDirectory(): String = "${appSupportDirectory()}/downloads"

private fun downloadPath(id: String): String? = if (SAFE_ID.matches(id)) "${downloadsDirectory()}/$id$EXTENSION" else null

/** The stored audio of a downloaded song, or null when it is not on the device. */
internal fun downloadedFile(id: String): NSURL? =
    downloadPath(id)?.takeIf { NSFileManager.defaultManager.fileExistsAtPath(it) }?.let { NSURL.fileURLWithPath(it) }

/**
 * Downloads as AAC files in Application Support/downloads, which [IosPlayer] plays in place of the
 * stream. A song counts as downloaded when its file is there; the song rows follow the files.
 *
 * ponytail: transfers run in the app's own session, so they stop when iOS suspends the app, and one
 * that fails is not retried by itself. A background URLSession is the upgrade.
 */
class IosDownloadRepository(
    private val database: MusicDatabase,
    private val connectivity: NetworkConnectivityObserver,
) : DownloadRepository {
    // One thread, so that the jobs and the files are only ever touched by one coroutine at a time.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val transfers = Semaphore(2)
    private val jobs = mutableMapOf<String, Job>()
    private val resolver = SongStreamResolver { database.songEntity(it) }
    private val files = NSFileManager.defaultManager

    private val mutableStates = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    override val states: StateFlow<Map<String, DownloadState>> = mutableStates

    private val reconciled: Job =
        scope.launch {
            try {
                reconcile()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.e("Could not reconcile the downloads", e, TAG)
            }
        }

    override fun download(mediaMetadata: MediaMetadata) {
        val id = mediaMetadata.id
        scope.launch {
            reconciled.join()
            when (mutableStates.value[id]) {
                DownloadState.QUEUED, DownloadState.DOWNLOADING, DownloadState.COMPLETED, DownloadState.REMOVING -> return@launch
                else -> Unit
            }
            setState(id, DownloadState.QUEUED)
            jobs[id] =
                scope.launch {
                    try {
                        transfers.withPermit {
                            setState(id, DownloadState.DOWNLOADING)
                            fetch(mediaMetadata)
                        }
                        setState(id, DownloadState.COMPLETED)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        Logger.e("Could not download $id", e, TAG)
                        setState(id, DownloadState.FAILED)
                        jobs.remove(id)
                    }
                }
        }
    }

    /** Downloads a song the library already has, as Android does for a liked song. */
    fun download(songId: String) {
        scope.launch {
            try {
                database.getSongByIdBlocking(songId)?.let { download(it.toMediaMetadata()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.e("Could not read the song $songId", e, TAG)
            }
        }
    }

    override fun remove(songId: String) {
        scope.launch { removeNow(songId) }
    }

    fun removeAll() {
        scope.launch {
            reconciled.join()
            mutableStates.value.keys.forEach { removeNow(it) }
        }
    }

    /** What the finished downloads take on disk. */
    fun sizeBytes(): Long =
        storedIds().orEmpty().sumOf { id ->
            (files.attributesOfItemAtPath("${downloadsDirectory()}/$id$EXTENSION", error = null)?.get(NSFileSize) as? NSNumber)
                ?.longLongValue ?: 0L
        }

    private fun setState(id: String, state: DownloadState?) =
        mutableStates.update { if (state == null) it - id else it + (id to state) }

    private suspend fun removeNow(id: String) {
        reconciled.join()
        if (id !in mutableStates.value) return
        setState(id, DownloadState.REMOVING)
        try {
            jobs.remove(id)?.cancelAndJoin()
            downloadPath(id)?.let { files.removeItemAtPath(it, error = null) }
            database.updateDownloadedInfo(id, false, null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Logger.e("Could not clear the download of $id", e, TAG)
        }
        setState(id, null)
    }

    /** The ids of the finished files, or null when the folder cannot be listed. */
    private fun storedIds(): List<String>? =
        files.contentsOfDirectoryAtPath(downloadsDirectory(), error = null)
            ?.filterIsInstance<String>()
            ?.filter { it.endsWith(EXTENSION) }
            ?.map { it.removeSuffix(EXTENSION) }

    /** Makes the rows say what the files say: what was left unfinished goes, a row without its file is no download. */
    private suspend fun reconcile() {
        val directory = downloadsDirectory()
        files.createDirectoryAtPath(directory, withIntermediateDirectories = true, attributes = null, error = null)
        // Downloads can be fetched again; they do not belong in the iCloud backup.
        NSURL.fileURLWithPath(directory, isDirectory = true).setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
        files.contentsOfDirectoryAtPath(directory, error = null)
            ?.filterIsInstance<String>()
            ?.filter { it.endsWith(PART_EXTENSION) }
            ?.forEach { files.removeItemAtPath("$directory/$it", error = null) }
        // Without the listing nothing is known about the files, so the rows are left alone.
        val stored = storedIds()?.toSet() ?: return
        val rows =
            (database.downloadedSongsByCreateDateAsc().first() + database.downloadedPodcastEpisodesByCreateDateAsc().first())
                .map { it.id }
                .toSet()
        (rows - stored).forEach { database.updateDownloadedInfo(it, false, null) }
        val kept =
            stored.filter { id ->
                // A file whose song is unknown cannot be listed or played from the library.
                (id in rows || database.songEntity(id) != null).also { known ->
                    if (!known) {
                        files.removeItemAtPath("$directory/$id$EXTENSION", error = null)
                    } else if (id !in rows) {
                        database.updateDownloadedInfo(id, true, nowLocalDateTime())
                    }
                }
            }
        mutableStates.update { states -> states + kept.associateWith { DownloadState.COMPLETED } }
    }

    private suspend fun fetch(metadata: MediaMetadata) {
        val id = metadata.id
        val path = requireNotNull(downloadPath(id)) { "Not a song id: $id" }
        val quality = PlatformContext.INSTANCE.dataStore.data.first()[DownloadAudioQualityKey].toEnum(AudioQuality.AUTO)
        val playback = resolver.resolve(id, quality, isMetered = connectivity.isMetered).getOrThrow()
        val written = downloadStream(playback, path)
        // A track queued without its metadata carries 0 for an unknown duration; the library uses -1.
        recordResolvedSong(
            database,
            if (metadata.duration <= 0) metadata.copy(duration = -1) else metadata,
            playback.videoDetails?.lengthSeconds?.toIntOrNull(),
            playback.videoDetails?.musicVideoType,
        )
        database.upsert(playback.toFormatEntity(id, written))
        database.updateDownloadedInfo(id, true, nowLocalDateTime())
    }
}
