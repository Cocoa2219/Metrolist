/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import kotlinx.atomicfu.atomic
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import okio.Buffer
import okio.EOFException
import okio.IOException

/**
 * One peer's stream over the relay. Every frame becomes one relay message, and an empty message
 * means "closed", since real frames are never empty.
 */
class RelayLink(
    private val sendBlob: (ByteArray) -> Boolean,
    private val onClosed: (RelayLink) -> Unit,
) : ConnectLink {
    private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    private val closed = atomic(false)
    private val buffer = Buffer()

    override val viaRelay = true

    fun deliver(blob: ByteArray) {
        if (blob.isEmpty()) finish(notifyPeer = false) else incoming.trySend(blob)
    }

    override suspend fun readFrame(timeoutMs: Long): ByteArray =
        withTimeoutOrNull(timeoutMs) {
            var size = 0
            var shift = 0
            while (true) {
                fill(1)
                val byte = buffer.readByte().toInt()
                size = size or ((byte and 0x7F) shl shift)
                if (byte and 0x80 == 0) break
                shift += 7
                if (shift > 28) throw IOException("Malformed frame length")
            }
            if (size !in 0..MAX_FRAME_BYTES) throw IOException("Frame too large: $size")
            fill(size.toLong())
            buffer.readByteArray(size.toLong())
        } ?: throw IOException("Relay read timed out")

    // Messages already delivered are still read after the link is closed.
    private suspend fun fill(byteCount: Long) {
        while (buffer.size < byteCount) {
            buffer.write(incoming.receiveCatching().getOrNull() ?: throw EOFException())
        }
    }

    override suspend fun writeFrame(bytes: ByteArray) {
        if (closed.value) throw IOException("Relay link closed")
        if (!sendBlob(lengthDelimited(bytes))) throw IOException("Relay unavailable")
    }

    override fun close() = finish(notifyPeer = true)

    private fun finish(notifyPeer: Boolean) {
        if (!closed.compareAndSet(expect = false, update = true)) return
        if (notifyPeer) sendBlob(ByteArray(0))
        incoming.close()
        onClosed(this)
    }
}
