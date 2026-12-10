package com.metrolist.music.core

private val CRC32_TABLE = IntArray(256) { n ->
    var c = n
    repeat(8) { c = if (c and 1 != 0) (c ushr 1) xor 0xEDB88320.toInt() else c ushr 1 }
    c
}

/** CRC-32 (IEEE 802.3, same as java.util.zip.CRC32) of [length] bytes starting at [offset]. */
fun crc32(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): Int {
    var crc = -1
    for (i in offset until offset + length) {
        crc = CRC32_TABLE[(crc xor bytes[i].toInt()) and 0xFF] xor (crc ushr 8)
    }
    return crc.inv()
}

fun MutableList<Byte>.addShortLe(value: Int) {
    add(value.toByte())
    add((value ushr 8).toByte())
}

fun MutableList<Byte>.addIntLe(value: Int) {
    addShortLe(value)
    addShortLe(value ushr 16)
}

/** Reads little-endian 16-bit samples; a trailing odd byte is ignored. */
fun ByteArray.toShortArrayLe(): ShortArray =
    ShortArray(size / 2) { i -> ((this[2 * i].toInt() and 0xFF) or (this[2 * i + 1].toInt() shl 8)).toShort() }

fun ShortArray.toByteArrayLe(): ByteArray {
    val bytes = ByteArray(size * 2)
    for (i in indices) {
        bytes[2 * i] = this[i].toByte()
        bytes[2 * i + 1] = (this[i].toInt() shr 8).toByte()
    }
    return bytes
}
