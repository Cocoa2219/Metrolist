package com.metrolist.music.playback

import com.metrolist.extraction.InnerTubeXPlayer
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.convert
import kotlinx.cinterop.plus
import kotlinx.cinterop.reinterpret
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSOutputStream
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.NSURLSession
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.setValue
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal const val PART_EXTENSION = ".part"

// Used when the stream does not name a chunk size; googlevideo serves ranges of this size at full speed.
private const val DEFAULT_CHUNK_BYTES = 8L * 1024 * 1024

/**
 * Fetches the whole stream of [playback] into the file at [path] and returns its size. The bytes go
 * to [path] plus [PART_EXTENSION] first, so a file at [path] is always a complete one.
 */
internal suspend fun downloadStream(playback: InnerTubeXPlayer.PlaybackData, path: String): Long {
    val files = NSFileManager.defaultManager
    val total =
        playback.format.contentLength?.takeIf { it > 0L }
            ?: get(playback, 0L..0L).let { downloadContentLength(it.status, it.contentRange, it.contentLength) }
    // googlevideo slows a request without an end down to playback speed, so the file is always
    // fetched in bounded ranges; the stream names their size when its client needs a certain one.
    val chunkSize =
        playback.rangeChunkSizeBytes.takeIf { it > 0L && (playback.useRangeChunks || playback.requireBoundedRange) }
            ?: DEFAULT_CHUNK_BYTES
    val part = path + PART_EXTENSION
    files.removeItemAtPath(part, error = null)
    val output = NSOutputStream(uRL = NSURL.fileURLWithPath(part), append = false)
    output.open()
    var written = 0L
    try {
        while (true) {
            val range = nextDownloadRange(written, chunkSize, total) ?: break
            val response = get(playback, range)
            // Only reachable with an unknown length that is a multiple of the chunk size.
            if (response.status == 416 && total == null && written > 0L) break
            // A server that ignores the range answers with the whole file.
            check(response.status == 206 || (response.status == 200 && written == 0L)) { "HTTP ${response.status}" }
            output.writeAll(response.data)
            val received = response.data.length.toLong()
            written += received
            if (response.status == 200 || received < range.last - range.first + 1) break
        }
        check(written > 0L && (total == null || written == total)) { "Incomplete download: $written of $total bytes" }
        output.close()
        files.removeItemAtPath(path, error = null)
        check(files.moveItemAtPath(part, toPath = path, error = null)) { "Cannot store $path" }
    } catch (e: Throwable) {
        output.close()
        files.removeItemAtPath(part, error = null)
        throw e
    }
    return written
}

private class Response(
    val status: Int,
    val data: NSData,
    val contentRange: String?,
    val contentLength: String?,
)

private suspend fun get(playback: InnerTubeXPlayer.PlaybackData, range: LongRange): Response =
    suspendCancellableCoroutine { continuation ->
        val request = NSMutableURLRequest.requestWithURL(requireNotNull(NSURL.URLWithString(playback.streamUrl)) { "Invalid stream URL" })
        request.setCachePolicy(NSURLRequestReloadIgnoringLocalCacheData)
        playback.streamHeaders.forEach { (name, value) -> request.setValue(value, forHTTPHeaderField = name) }
        request.setValue("bytes=${range.first}-${range.last}", forHTTPHeaderField = "Range")
        val task =
            NSURLSession.sharedSession.dataTaskWithRequest(request) { data, response, error ->
                val http = response as? NSHTTPURLResponse
                if (data != null && http != null) {
                    continuation.resume(
                        Response(
                            status = http.statusCode.toInt(),
                            data = data,
                            contentRange = http.valueForHTTPHeaderField("Content-Range"),
                            contentLength = http.valueForHTTPHeaderField("Content-Length"),
                        ),
                    )
                } else {
                    continuation.resumeWithException(IllegalStateException(error?.localizedDescription ?: "No response"))
                }
            }
        continuation.invokeOnCancellation { task.cancel() }
        task.resume()
    }

private fun NSOutputStream.writeAll(data: NSData) {
    val bytes = data.bytes?.reinterpret<UByteVar>() ?: return
    val length = data.length.toLong()
    var done = 0L
    while (done < length) {
        val count = write(bytes + done, maxLength = (length - done).convert())
        check(count > 0) { streamError?.localizedDescription ?: "Cannot write the download" }
        done += count
    }
}
