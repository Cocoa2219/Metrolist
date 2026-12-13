package com.metrolist.music.playback

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class WebmOpusTest {
    private val packet1 = byteArrayOf(0xFC.toByte(), 1, 2, 3)
    private val packet2 = ByteArray(200) { if (it == 0) 0xFC.toByte() else it.toByte() }
    private val packet3 = byteArrayOf(0xFC.toByte(), 9)
    private val packet4 = byteArrayOf(0xFC.toByte(), 7, 7)

    @Test
    fun rewrapsOpusIntoCaf() {
        val caf = webmOpusToCaf(webm())

        assertEquals("caff", caf.decodeToString(0, 4))
        assertEquals(1, int(caf, 4, 2))
        assertEquals(0, int(caf, 6, 2))
        val chunks = chunks(caf)
        assertEquals(listOf("desc", "chan", "pakt", "data"), chunks.map { it.first })

        val desc = chunks[0].second
        assertEquals(32, desc.size)
        assertEquals(48_000.0, Double.fromBits(long(desc, 0)))
        assertEquals("opus", desc.decodeToString(8, 12))
        assertEquals(listOf(0L, 0L, 960L, 2L, 0L), (12 until 32 step 4).map { int(desc, it, 4) })

        assertContentEquals(byteArrayOf(0, 0x65, 0, 2, 0, 0, 0, 0, 0, 0, 0, 0), chunks[1].second)

        val pakt = chunks[2].second
        assertEquals(4L, long(pakt, 0))
        assertEquals(4L * 960 - 312 - 648, long(pakt, 8))
        assertEquals(312L, int(pakt, 16, 4))
        assertEquals(648L, int(pakt, 20, 4))
        assertContentEquals(byteArrayOf(4, 0x81.toByte(), 0x48, 2, 3), pakt.copyOfRange(24, pakt.size))

        assertContentEquals(byteArrayOf(0, 0, 0, 0) + packet1 + packet2 + packet3 + packet4, chunks[3].second)
    }

    @Test
    fun ignoresDiscardPaddingBeforeTheLastBlock() {
        val pakt = chunks(webmOpusToCaf(webm(trailingBlock = true)))[2].second
        assertEquals(5L, long(pakt, 0))
        assertEquals(5L * 960 - 312, long(pakt, 8))
        assertEquals(0L, int(pakt, 20, 4))
    }

    @Test
    fun rejectsOtherCodecs() {
        assertFailsWith<IllegalArgumentException> { webmOpusToCaf(webm(codec = "A_VORBIS")) }
    }

    @Test
    fun rejectsLacedBlocks() {
        assertFailsWith<IllegalArgumentException> { webmOpusToCaf(webm(flags = 0x02)) }
    }

    @Test
    fun rejectsPacketsOfDifferentDurations() {
        // TOC 0xF4: CELT config 30, 10 ms.
        assertFailsWith<IllegalArgumentException> { webmOpusToCaf(webm(firstToc = 0xF4)) }
    }

    @Test
    fun rejectsChannelMappings() {
        assertFailsWith<IllegalArgumentException> { webmOpusToCaf(webm(mappingFamily = 1)) }
        assertFailsWith<IllegalArgumentException> { webmOpusToCaf(webm(channels = 6)) }
    }

    @Test
    fun rejectsOutputGain() {
        assertFailsWith<IllegalArgumentException> { webmOpusToCaf(webm(outputGain = 0x0100)) }
    }

    @Test
    fun rejectsTruncatedInput() {
        val bytes = webm()
        assertFailsWith<IllegalArgumentException> { webmOpusToCaf(bytes.copyOf(bytes.size - 2)) }
    }

    private fun webm(
        codec: String = "A_OPUS",
        flags: Int = 0x80,
        firstToc: Int = 0xFC,
        channels: Int = 2,
        mappingFamily: Int = 0,
        outputGain: Int = 0,
        trailingBlock: Boolean = false,
    ): ByteArray {
        val opusHead =
            "OpusHead".encodeToByteArray() +
                byteArrayOf(1, channels.toByte(), 0x38, 0x01) + // version, channels, pre-skip 312 (LE)
                byteArrayOf(0x80.toByte(), 0xBB.toByte(), 0, 0) + // input sample rate 48000 (LE)
                byteArrayOf(outputGain.toByte(), (outputGain shr 8).toByte(), mappingFamily.toByte()) // output gain (LE), mapping family
        val first = packet1.copyOf().also { it[0] = firstToc.toByte() }
        fun simpleBlock(packet: ByteArray, blockFlags: Int = 0x80) = el(0xA3, byteArrayOf(0x81.toByte(), 0, 0, blockFlags.toByte()) + packet)
        return el(0x1A45DFA3, el(0x4282, "webm".encodeToByteArray())) +
            id(0x18538067) + UNKNOWN_SIZE +
            el(0x1549A966, el(0x2AD7B1, uint(1_000_000, 3))) +
            el(
                0x1654AE6B,
                el(
                    0xAE,
                    el(0xD7, uint(1, 1)),
                    el(0x86, codec.encodeToByteArray()),
                    el(0x63A2, opusHead),
                    el(0x56AA, uint(6_500_000, 4)),
                    el(0x56BB, uint(80_000_000, 4)),
                    el(0xE1, el(0x9F, uint(channels.toLong(), 1)), el(0xB5, uint(48_000.0f.toRawBits().toLong(), 4))),
                ),
            ) +
            el(0xEC, ByteArray(5)) +
            el(0x1C53BB6B, ByteArray(3)) +
            id(0x1F43B675) + UNKNOWN_SIZE +
            el(0xE7, uint(0, 1)) +
            simpleBlock(first, flags) +
            simpleBlock(packet2) +
            simpleBlock(packet3) +
            el(
                0x1F43B675,
                el(0xE7, uint(60, 1)),
                el(0xA0, el(0xA1, byteArrayOf(0x81.toByte(), 0, 0, 0) + packet4), el(0x75A2, uint(13_500_000, 4))),
                if (trailingBlock) simpleBlock(packet3) else ByteArray(0),
            )
    }

    private fun id(id: Long): ByteArray = uint(id, (64 - id.countLeadingZeroBits() + 7) / 8)

    private fun el(elementId: Long, vararg children: ByteArray): ByteArray {
        val body = children.fold(ByteArray(0)) { acc, child -> acc + child }
        val size =
            if (body.size < 0x7F) {
                byteArrayOf((0x80 or body.size).toByte())
            } else {
                byteArrayOf((0x40 or (body.size ushr 8)).toByte(), body.size.toByte())
            }
        return id(elementId) + size + body
    }

    private fun uint(value: Long, bytes: Int) = ByteArray(bytes) { (value ushr (8 * (bytes - 1 - it))).toByte() }

    private fun long(bytes: ByteArray, at: Int) = (0 until 8).fold(0L) { acc, i -> (acc shl 8) or (bytes[at + i].toLong() and 0xFF) }

    private fun int(bytes: ByteArray, at: Int, length: Int) = (0 until length).fold(0L) { acc, i -> (acc shl 8) or (bytes[at + i].toLong() and 0xFF) }

    private fun chunks(caf: ByteArray): List<Pair<String, ByteArray>> {
        val chunks = mutableListOf<Pair<String, ByteArray>>()
        var pos = 8
        while (pos < caf.size) {
            val size = long(caf, pos + 4).toInt()
            chunks += caf.decodeToString(pos, pos + 4) to caf.copyOfRange(pos + 12, pos + 12 + size)
            pos += 12 + size
        }
        assertEquals(caf.size, pos)
        return chunks
    }

    private companion object {
        val UNKNOWN_SIZE = byteArrayOf(0x01, -1, -1, -1, -1, -1, -1, -1)
    }
}
