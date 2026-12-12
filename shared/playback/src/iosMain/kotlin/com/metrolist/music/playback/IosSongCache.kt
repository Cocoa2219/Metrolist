package com.metrolist.music.playback

import co.touchlab.kermit.Logger
import com.metrolist.extraction.InnerTubeXPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSFileSize
import platform.Foundation.NSNumber
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSURL
import platform.Foundation.NSUserDomainMask
import platform.Foundation.timeIntervalSince1970

private const val TAG = "IosSongCache"
private const val EXTENSION = ".m4a"

// The id becomes a file name.
private val SAFE_ID = Regex("[A-Za-z0-9_-]+")

/**
 * Streamed songs kept as AAC files in Caches/songs, which [IosPlayer] plays in place of the stream
 * the next time. iOS may empty Caches when the device runs out of space.
 *
 * ponytail: AVPlayer does not hand out the bytes it streams, so a song is fetched a second time to
 * be stored, one song at a time. A resource loader that feeds the player from the file as it grows
 * is the upgrade.
 */
internal object IosSongCache {
    // One thread, so that the jobs are only ever touched by one coroutine at a time.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val transfer = Mutex()
    private val jobs = mutableMapOf<String, Job>()
    private val files = NSFileManager.defaultManager

    /** Bumped whenever songs are added to the folder or taken out of it. */
    val revision = MutableStateFlow(0)

    private val directory: String by lazy {
        val caches = NSSearchPathForDirectoriesInDomains(NSCachesDirectory, NSUserDomainMask, true).firstOrNull() as? String
        "${requireNotNull(caches) { "No Caches directory" }}/songs".also {
            files.createDirectoryAtPath(it, withIntermediateDirectories = true, attributes = null, error = null)
        }
    }

    private fun path(id: String): String? = if (SAFE_ID.matches(id)) "$directory/$id$EXTENSION" else null

    /** Whether [id] is cached, without counting as a use. */
    fun has(id: String): Boolean = path(id)?.let { files.fileExistsAtPath(it) } == true

    /** The stored audio of [id], or null when it is not cached. Asking counts as a use: the file moves to the end of the eviction order. */
    fun file(id: String): NSURL? {
        val path = path(id)?.takeIf { files.fileExistsAtPath(it) } ?: return null
        files.setAttributes(mapOf<Any?, Any?>(NSFileModificationDate to NSDate()), ofItemAtPath = path, error = null)
        return NSURL.fileURLWithPath(path)
    }

    /** Stores the stream of [playback] in the background, then deletes the least recently used songs beyond [maxBytes] (null: no limit). */
    fun store(id: String, playback: InnerTubeXPlayer.PlaybackData, maxBytes: Long?) {
        val path = path(id) ?: return
        scope.launch {
            if (id in jobs || files.fileExistsAtPath(path)) return@launch
            jobs[id] =
                launch {
                    try {
                        transfer.withLock {
                            downloadStream(playback, path)
                            if (maxBytes != null) {
                                songCacheEvictions(stored(), maxBytes).forEach { files.removeItemAtPath("$directory/$it", error = null) }
                            }
                            revision.value++
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        Logger.w("Could not cache $id", e, TAG)
                    } finally {
                        jobs.remove(id)
                    }
                }
        }
    }

    /** Deletes the file of [id], for one that does not play. */
    fun discard(id: String) {
        path(id)?.let { files.removeItemAtPath(it, error = null) }
        revision.value++
    }

    fun sizeBytes(): Long = stored().sumOf { it.bytes }

    fun clear() {
        scope.launch {
            jobs.values.toList().forEach { it.cancelAndJoin() }
            files.contentsOfDirectoryAtPath(directory, error = null)?.forEach { files.removeItemAtPath("$directory/$it", error = null) }
            revision.value++
        }
    }

    /** The cached song ids, most recently used first. */
    fun ids(): List<String> = stored().sortedByDescending { it.lastUsed }.map { it.name.removeSuffix(EXTENSION) }

    private fun stored(): List<CachedSongFile> =
        files.contentsOfDirectoryAtPath(directory, error = null)
            .orEmpty()
            .filterIsInstance<String>()
            .filter { it.endsWith(EXTENSION) }
            .map { name ->
                val attributes = files.attributesOfItemAtPath("$directory/$name", error = null)
                CachedSongFile(
                    name = name,
                    bytes = (attributes?.get(NSFileSize) as? NSNumber)?.longLongValue ?: 0L,
                    lastUsed = (attributes?.get(NSFileModificationDate) as? NSDate)?.timeIntervalSince1970 ?: 0.0,
                )
            }
}

/** What the cached songs take on disk. */
fun songCacheSizeBytes(): Long =
    try {
        IosSongCache.sizeBytes()
    } catch (e: Throwable) {
        Logger.w("Could not measure the song cache", e, TAG)
        0L
    }

fun clearSongCache() = IosSongCache.clear()

/** The cached song ids, most recently used first, again whenever songs are cached or evicted. */
fun cachedSongIds(): Flow<List<String>> = IosSongCache.revision.map { IosSongCache.ids() }
