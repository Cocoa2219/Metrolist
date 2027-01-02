package com.metrolist.innertube

import io.ktor.utils.io.jvm.javaio.toByteReadChannel
import kotlinx.coroutines.Dispatchers
import java.io.FilterInputStream
import java.io.InputStream

/**
 * Upload a song to YouTube Music without buffering the file in memory.
 * @param filename The name of the file
 * @param contentLength The file size in bytes
 * @param content Opens the file for streaming
 * @param onProgress Callback for upload progress (0.0 to 1.0)
 * @return true if upload succeeded
 */
suspend fun YouTube.uploadSong(
    filename: String,
    contentLength: Long,
    content: () -> InputStream,
    onProgress: ((Float) -> Unit)? = null,
): Result<Boolean> =
    uploadSongChannel(filename, contentLength, onProgress) {
        UploadProgressInputStream(content(), contentLength) { progress ->
            onProgress?.invoke(0.05f + progress * 0.95f)
        }.toByteReadChannel(Dispatchers.IO)
    }

internal class UploadProgressInputStream(
    input: InputStream,
    private val contentLength: Long,
    private val onProgress: (Float) -> Unit,
) : FilterInputStream(input) {
    private var bytesRead = 0L

    override fun read(): Int =
        super.read().also { value ->
            if (value >= 0) reportBytesRead(1)
        }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int =
        super.read(buffer, offset, length).also { count ->
            if (count > 0) reportBytesRead(count)
        }

    private fun reportBytesRead(count: Int) {
        bytesRead += count
        onProgress((bytesRead.toFloat() / contentLength).coerceAtMost(1f))
    }
}
