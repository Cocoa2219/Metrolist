package com.metrolist.music.playback

import com.metrolist.extraction.InnerTubeXPlayer
import com.metrolist.music.connect.toByteArray
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import platform.Foundation.NSData
import platform.Foundation.NSDataReadingMappedIfSafe
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import platform.Foundation.dataWithBytesNoCopy
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.writeToFile

// The whole file is held in memory twice (WebM and CAF) while it is rewrapped; a longer stream plays as AAC.
internal const val MAX_OPUS_REMUX_BYTES = 32L * 1024 * 1024

/** CAFs in a row that AVPlayer would not open before the run plays AAC only. */
private const val MAX_CAF_FAILURES = 3

private const val PREFIX = "opus-"

internal fun InnerTubeXPlayer.PlaybackData.isWebmOpus(): Boolean = format.mimeType.startsWith("audio/webm") && "opus" in format.mimeType

/**
 * Plays YouTube's Opus stream, which AVPlayer cannot open as WebM, by rewrapping it into a CAF file.
 *
 * ponytail: playback waits for the whole download; an AVAssetResourceLoader that feeds the CAF as it
 * arrives is the upgrade.
 */
internal object IosOpusStream {
    // Not cancelled with a caller, so that a download a cancelled prepare started is still there for the load that follows.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // All state is only touched from the main thread.
    private val rejected = mutableSetOf<String>()
    private val downloads = mutableMapOf<String, Deferred<String>>()
    private val temporary = ArrayDeque<String>()
    private var failedInARow = 0

    // Downloads outlive their callers, so a few may finish together: only one holds its file in memory at a time.
    private val rewrapping = Mutex()

    init {
        // Left by an earlier run; iOS empties tmp only while the app is not running.
        NSFileManager.defaultManager.contentsOfDirectoryAtPath(NSTemporaryDirectory(), error = null)
            ?.filterIsInstance<String>()
            ?.filter { it.startsWith(PREFIX) }
            ?.forEach { remove(NSTemporaryDirectory() + it) }
    }

    private fun remove(path: String) {
        NSFileManager.defaultManager.removeItemAtPath(path, error = null)
    }

    private fun temporaryPath(id: String) = NSTemporaryDirectory() + "$PREFIX$id.caf"

    /** Plays [id] as AAC for the rest of the run, after AVPlayer refused or failed its CAF. */
    fun reject(id: String) {
        rejected += id
        if (IosSongCache.isSafeId(id)) remove(temporaryPath(id))
    }

    /** Whether AVPlayer opened a CAF; after a few it would not open in a row, the run plays AAC only. */
    fun opened(id: String, ok: Boolean) {
        if (ok) {
            failedInARow = 0
        } else {
            failedInARow++
            reject(id)
        }
    }

    // The id becomes a file name.
    fun allowed(id: String): Boolean = failedInARow < MAX_CAF_FAILURES && id !in rejected && IosSongCache.isSafeId(id)

    fun downloading(id: String): Boolean = id in downloads

    /** The CAF of [id] that a download left in tmp, with the song cache off or cleared meanwhile. */
    fun temporaryFile(id: String): String? = temporaryPath(id).takeIf { allowed(id) && NSFileManager.defaultManager.fileExistsAtPath(it) }

    /**
     * The path of the CAF of [playback], downloaded and rewrapped once however often it is asked for:
     * a caller that is cancelled or stops waiting leaves the download running for the next one.
     * With [cache] on the song cache takes the file; otherwise it stays in tmp, where all but the
     * last three are deleted, except the files [inUse] by a player.
     */
    suspend fun fetch(
        id: String,
        playback: InnerTubeXPlayer.PlaybackData,
        cache: Boolean,
        maxBytes: Long?,
        inUse: () -> Set<String>,
    ): String =
        downloads.getOrPut(id) {
            val clears = IosSongCache.clears
            scope.async {
                try {
                    val path = temporaryPath(id)
                    // Written atomically, so one that is there is complete.
                    if (!NSFileManager.defaultManager.fileExistsAtPath(path)) rewrap(playback, path)
                    val kept = if (cache) IosSongCache.adopt(id, path, maxBytes, clears) else path
                    if (kept == path) {
                        temporary.remove(path)
                        temporary.addLast(path)
                        val keep = inUse()
                        temporary.filter { it != path && it !in keep }.take((temporary.size - 3).coerceAtLeast(0)).forEach {
                            temporary.remove(it)
                            remove(it)
                        }
                    }
                    kept
                } finally {
                    downloads.remove(id)
                }
            }
        }.await()

    /** Downloads the WebM of [playback], rewraps it and writes it to [cafPath] atomically. */
    @OptIn(BetaInteropApi::class)
    private suspend fun rewrap(playback: InnerTubeXPlayer.PlaybackData, cafPath: String) =
        withContext(Dispatchers.Default) {
            require((playback.format.contentLength ?: 0L) in 1..MAX_OPUS_REMUX_BYTES) { "Opus stream of unknown or too large size" }
            val webmPath = NSTemporaryDirectory() + PREFIX + NSUUID().UUIDString + ".webm"
            try {
                downloadStream(playback, webmPath)
                rewrapping.withLock {
                    // A pool of its own, or the autoreleased file data lives as long as the worker thread.
                    autoreleasepool {
                        // Mapped, so that only the ByteArray copy of the WebM takes memory.
                        val webm = checkNotNull(NSData.dataWithContentsOfFile(webmPath, options = NSDataReadingMappedIfSafe, error = null)) { "Cannot read $webmPath" }
                        val caf = webmOpusToCaf(webm.toByteArray())
                        val written =
                            caf.usePinned {
                                NSData.dataWithBytesNoCopy(it.addressOf(0), length = caf.size.convert(), freeWhenDone = false).writeToFile(cafPath, atomically = true)
                            }
                        check(written) { "Cannot store $cafPath" }
                    }
                }
            } finally {
                remove(webmPath)
            }
        }
}
