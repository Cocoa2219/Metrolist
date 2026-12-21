/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import okio.Buffer

/**
 * A connection to one peer: a LAN socket or a virtual stream through the relay. It carries whole
 * frames; on the wire each one is prefixed with its length as a varint.
 */
interface ConnectLink {
    val viaRelay: Boolean

    /** Throws an [okio.IOException] when the peer closed the link or sent nothing for [timeoutMs]. */
    suspend fun readFrame(timeoutMs: Long): ByteArray

    suspend fun writeFrame(bytes: ByteArray)

    fun close()
}

const val MAX_FRAME_BYTES = 64 * 1024

fun lengthDelimited(frame: ByteArray): ByteArray {
    val buffer = Buffer()
    var size = frame.size
    while (size and 0x7F.inv() != 0) {
        buffer.writeByte((size and 0x7F) or 0x80)
        size = size ushr 7
    }
    buffer.writeByte(size)
    return buffer.write(frame).readByteArray()
}
