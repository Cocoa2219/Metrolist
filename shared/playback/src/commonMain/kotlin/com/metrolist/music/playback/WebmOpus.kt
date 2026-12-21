package com.metrolist.music.playback

// Masters whose children are read inline, ignoring their size, so an unknown-size Segment or Cluster needs no special case.
private val DESCEND = setOf(0x18538067L, 0x1F43B675L, 0x1654AE6BL, 0xAEL, 0xE1L, 0xA0L)

/**
 * Rewraps the Opus packets of a single-track WebM into a CAF that AVPlayer plays, without
 * re-encoding. Throws [IllegalArgumentException] on anything it does not support.
 */
fun webmOpusToCaf(webm: ByteArray): ByteArray {
    val reader = EbmlReader(webm)
    var track = -1L
    var head: ByteArray? = null
    var trackChannels = -1
    var discardNs = 0L
    // Where each packet starts and ends in [webm], so the audio is copied once, into the CAF.
    val packets = mutableListOf<IntRange>()
    while (reader.pos < webm.size) {
        val id = reader.vint(keepMarker = true)
        val size = reader.vint(keepMarker = false)
        if (id in DESCEND) {
            // DiscardPadding trims the end only when it belongs to the last block.
            if (id == 0xA0L) discardNs = 0L
            continue
        }
        require(size >= 0) { "Unknown size on element ${id.toString(16)}" }
        require(size <= webm.size - reader.pos) { "Truncated WebM" }
        val start = reader.pos
        val end = start + size.toInt()
        when (id) {
            0xD7L -> {
                val number = uint(webm, start, end)
                require(track == -1L || track == number) { "More than one track" }
                track = number
            }
            0x86L -> require(webm.decodeToString(start, end).trimEnd('\u0000') == "A_OPUS") { "Not Opus" }
            0x63A2L -> head = webm.copyOfRange(start, end)
            0x6D80L -> throw IllegalArgumentException("Encoded tracks are not supported")
            0x9FL -> trackChannels = uint(webm, start, end).toInt()
            0x75A2L -> discardNs = sint(webm, start, end)
            0xA3L, 0xA1L -> {
                val blockTrack = reader.vint(keepMarker = false)
                val flags = reader.pos + 2
                require(flags < end) { "Truncated block" }
                if (track != -1L && blockTrack == track) {
                    require(webm[flags].toInt() and 0x06 == 0) { "Laced blocks are not supported" }
                    require(flags + 1 < end) { "Empty block" }
                    if (id == 0xA3L) discardNs = 0L
                    packets += flags + 1 until end
                }
            }
        }
        reader.pos = end
    }

    val opusHead = requireNotNull(head) { "No OpusHead" }
    require(opusHead.size >= 19 && opusHead.decodeToString(0, 8) == "OpusHead") { "Invalid OpusHead" }
    // RFC 7845: the upper nibble is the major version, which must be 0.
    require(opusHead[8].toInt() in 1..15) { "Unsupported OpusHead version" }
    val channels = opusHead[9].toInt() and 0xFF
    require(channels == 1 || channels == 2) { "Unsupported channel count $channels" }
    require(trackChannels == -1 || trackChannels == channels) { "Channel count mismatch" }
    // CAF has no field for the output gain, so a non-zero one would play at the wrong level.
    require(opusHead[16].toInt() == 0 && opusHead[17].toInt() == 0) { "Unsupported output gain" }
    require(opusHead[18].toInt() == 0) { "Unsupported channel mapping" }
    val preSkip = (opusHead[10].toInt() and 0xFF) or ((opusHead[11].toInt() and 0xFF) shl 8)

    require(packets.isNotEmpty()) { "No Opus packets" }
    val framesPerPacket = opusPacketSamples(webm, packets[0])
    require(packets.all { opusPacketSamples(webm, it) == framesPerPacket }) { "Packets of different durations" }
    val remainder = (discardNs * 48_000 / 1_000_000_000).coerceIn(0L, framesPerPacket - 1L).toInt()
    val validFrames = packets.size.toLong() * framesPerPacket - preSkip - remainder
    require(validFrames > 0) { "No audio" }

    val sizes = packets.map { ber(it.last - it.first + 1) }
    val paktSize = 24 + sizes.sumOf { it.size }
    val dataSize = 4 + packets.sumOf { it.last - it.first + 1 }
    val out = BigEndianWriter(8 + 12 + 32 + 12 + 12 + 12 + paktSize + 12 + dataSize)
    out.ascii("caff").u16(1).u16(0)
    out.ascii("desc").i64(32)
    out.i64(48_000.0.toRawBits()).ascii("opus").u32(0).u32(0).u32(framesPerPacket).u32(channels).u32(0)
    out.ascii("chan").i64(12)
    out.u32(if (channels == 1) 0x00640001 else 0x00650002).u32(0).u32(0)
    out.ascii("pakt").i64(paktSize.toLong())
    out.i64(packets.size.toLong()).i64(validFrames).u32(preSkip).u32(remainder)
    sizes.forEach { out.bytes(it) }
    out.ascii("data").i64(dataSize.toLong())
    out.u32(0)
    packets.forEach { out.bytes(webm, it.first, it.last + 1) }
    return out.buffer
}

/** The samples at 48 kHz in an Opus packet, from its TOC byte (RFC 6716 §3.1). */
private fun opusPacketSamples(bytes: ByteArray, packet: IntRange): Int {
    val toc = bytes[packet.first].toInt() and 0xFF
    val config = toc ushr 3
    val frame =
        when {
            config < 12 -> intArrayOf(480, 960, 1920, 2880)[config % 4]
            config < 16 -> intArrayOf(480, 960)[config % 2]
            else -> intArrayOf(120, 240, 480, 960)[config % 4]
        }
    val count =
        when (toc and 3) {
            0 -> 1
            1, 2 -> 2
            else -> {
                require(packet.last > packet.first) { "Truncated Opus packet" }
                bytes[packet.first + 1].toInt() and 0x3F
            }
        }
    // At most 120 ms of audio per packet.
    require(count > 0 && frame * count <= 5760) { "Invalid Opus packet" }
    return frame * count
}

private class EbmlReader(private val bytes: ByteArray) {
    var pos = 0

    /** Reads a variable-length integer; -1 for a size whose value bits are all 1 (unknown). */
    fun vint(keepMarker: Boolean): Long {
        require(pos < bytes.size) { "Truncated WebM" }
        val first = bytes[pos].toInt() and 0xFF
        require(first != 0) { "Invalid vint" }
        val length = first.countLeadingZeroBits() - 23
        require(pos + length <= bytes.size) { "Truncated WebM" }
        val mask = 0xFF ushr length
        var value = (if (keepMarker) first else first and mask).toLong()
        var allOnes = first and mask == mask
        for (i in 1 until length) {
            val b = bytes[pos + i].toInt() and 0xFF
            value = (value shl 8) or b.toLong()
            allOnes = allOnes && b == 0xFF
        }
        pos += length
        return if (!keepMarker && allOnes) -1L else value
    }
}

private fun uint(bytes: ByteArray, from: Int, to: Int): Long {
    var value = 0L
    for (i in from until to) value = (value shl 8) or (bytes[i].toLong() and 0xFF)
    return value
}

private fun sint(bytes: ByteArray, from: Int, to: Int): Long {
    if (from == to) return 0L
    var value = bytes[from].toLong() // sign-extends the first byte
    for (i in from + 1 until to) value = (value shl 8) or (bytes[i].toLong() and 0xFF)
    return value
}

/** CAF's variable-length integer: big-endian base 128, the high bit set on all but the last byte. */
private fun ber(value: Int): ByteArray {
    var length = 1
    while (value ushr (7 * length) != 0) length++
    return ByteArray(length) { i ->
        val shift = 7 * (length - 1 - i)
        ((value ushr shift) and 0x7F or (if (i < length - 1) 0x80 else 0)).toByte()
    }
}

private class BigEndianWriter(size: Int) {
    val buffer = ByteArray(size)
    private var pos = 0

    fun bytes(value: ByteArray, from: Int = 0, to: Int = value.size) = apply {
        value.copyInto(buffer, pos, from, to)
        pos += to - from
    }

    fun ascii(value: String) = bytes(value.encodeToByteArray())

    fun u16(value: Int) = apply { repeat(2) { buffer[pos++] = (value ushr (8 * (1 - it))).toByte() } }

    fun u32(value: Int) = apply { repeat(4) { buffer[pos++] = (value ushr (8 * (3 - it))).toByte() } }

    fun i64(value: Long) = apply { repeat(8) { buffer[pos++] = (value ushr (8 * (7 - it))).toByte() } }
}
