package com.metrolist.music.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class BytesTest {
    private val random = Random(26)

    @Test
    fun crc32MatchesJavaUtilZip() {
        repeat(200) {
            val bytes = random.nextBytes(random.nextInt(0, 4096))
            val offset = random.nextInt(0, bytes.size + 1)
            val length = random.nextInt(0, bytes.size - offset + 1)
            val expected = CRC32().apply { update(bytes, offset, length) }.value.toInt()
            assertEquals(expected, crc32(bytes, offset, length))
        }
        assertEquals(0xCBF43926.toInt(), crc32("123456789".encodeToByteArray()))
    }

    @Test
    fun littleEndianHelpersMatchByteBuffer() {
        repeat(200) {
            val bytes = random.nextBytes(random.nextInt(0, 513))
            val shorts = ShortArray(bytes.size / 2)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
            assertContentEquals(shorts, bytes.toShortArrayLe())
            assertContentEquals(bytes.copyOf(shorts.size * 2), shorts.toByteArrayLe())

            val short = random.nextInt(0, 0x10000)
            val int = random.nextInt()
            val expected = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN).putShort(short.toShort()).putInt(int).array()
            val actual = mutableListOf<Byte>().apply { addShortLe(short); addIntLe(int) }.toByteArray()
            assertContentEquals(expected, actual)
        }
    }
}
