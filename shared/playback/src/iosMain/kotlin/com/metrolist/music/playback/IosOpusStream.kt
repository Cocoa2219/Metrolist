package com.metrolist.music.playback

import com.metrolist.extraction.InnerTubeXPlayer
import com.metrolist.music.connect.toByteArray
import com.metrolist.music.connect.toNSData
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.autoreleasepool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.writeToFile

// The whole file is held in memory a few times over while it is rewrapped; a longer stream plays as AAC.
internal const val MAX_OPUS_REMUX_BYTES = 64L * 1024 * 1024

internal fun InnerTubeXPlayer.PlaybackData.isWebmOpus(): Boolean = format.mimeType.startsWith("audio/webm") && "opus" in format.mimeType

/**
 * Plays YouTube's Opus stream, which AVPlayer cannot open as WebM, by rewrapping it into a CAF file.
 *
 * ponytail: playback waits for the whole download; an AVAssetResourceLoader that feeds the CAF as it
 * arrives is the upgrade.
 */
internal object IosOpusStream {
    // Only touched from the player's main thread.
    private val rejected = mutableSetOf<String>()

    /** Plays [id] as AAC for the rest of the run, after AVPlayer refused or failed its CAF. */
    fun reject(id: String) {
        rejected += id
    }

    fun allowed(id: String): Boolean = id !in rejected

    // Only touched from the player's main thread.
    private val temporary = ArrayDeque<String>()

    /**
     * Where the Opus of [id] goes when the song cache is off. iOS empties tmp only while the app is not
     * running, so all but the last three are deleted: the playing song, the one fading out, the one prepared.
     */
    fun temporaryPath(id: String): String {
        val path = NSTemporaryDirectory() + "opus-$id.caf"
        temporary.remove(path)
        temporary.addLast(path)
        while (temporary.size > 3) NSFileManager.defaultManager.removeItemAtPath(temporary.removeFirst(), error = null)
        return path
    }

    /** Downloads the WebM of [playback], rewraps it and writes it to [cafPath] atomically. */
    @OptIn(BetaInteropApi::class)
    suspend fun fetch(playback: InnerTubeXPlayer.PlaybackData, cafPath: String) =
        withContext(Dispatchers.Default) {
            require((playback.format.contentLength ?: 0L) in 1..MAX_OPUS_REMUX_BYTES) { "Opus stream of unknown or too large size" }
            // Unique, so that a cancelled fetch of the same song cannot delete this one's download.
            val webmPath = NSTemporaryDirectory() + "opus-" + NSUUID().UUIDString + ".webm"
            try {
                downloadStream(playback, webmPath)
                // A pool of its own, or the autoreleased file data lives as long as the worker thread.
                autoreleasepool {
                    val webm = requireNotNull(NSData.dataWithContentsOfFile(webmPath)) { "Cannot read $webmPath" }.toByteArray()
                    check(webmOpusToCaf(webm).toNSData().writeToFile(cafPath, atomically = true)) { "Cannot store $cafPath" }
                }
            } finally {
                NSFileManager.defaultManager.removeItemAtPath(webmPath, error = null)
            }
        }
}
