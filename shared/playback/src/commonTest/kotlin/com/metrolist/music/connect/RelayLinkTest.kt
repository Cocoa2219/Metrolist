package com.metrolist.music.connect

import kotlinx.coroutines.runBlocking
import okio.EOFException
import okio.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class RelayLinkTest {
    /** Two links wired back to back, as the relay would deliver them. */
    private fun pair(): Pair<RelayLink, RelayLink> {
        lateinit var a: RelayLink
        lateinit var b: RelayLink
        a = RelayLink(sendBlob = { b.deliver(it); true }, onClosed = {})
        b = RelayLink(sendBlob = { a.deliver(it); true }, onClosed = {})
        return a to b
    }

    @Test
    fun framesArriveWholeAndInOrder() =
        runBlocking {
            val (a, b) = pair()
            val large = ByteArray(300) { it.toByte() }
            a.writeFrame(byteArrayOf(1, 2, 3))
            a.writeFrame(large)

            assertContentEquals(byteArrayOf(1, 2, 3), b.readFrame(1_000))
            assertContentEquals(large, b.readFrame(1_000))
        }

    @Test
    fun eachFrameIsOneLengthPrefixedMessage() =
        runBlocking {
            val sent = mutableListOf<ByteArray>()
            val link = RelayLink(sendBlob = { sent += it; true }, onClosed = {})
            link.writeFrame(byteArrayOf(7, 8))
            link.writeFrame(ByteArray(300))

            assertContentEquals(byteArrayOf(2, 7, 8), sent[0])
            assertContentEquals(byteArrayOf(0xAC.toByte(), 2) + ByteArray(300), sent[1])
        }

    @Test
    fun aFrameSplitAcrossMessagesIsReassembled() =
        runBlocking {
            val link = RelayLink(sendBlob = { true }, onClosed = {})
            link.deliver(byteArrayOf(3, 1))
            link.deliver(byteArrayOf(2, 3, 1, 9))

            assertContentEquals(byteArrayOf(1, 2, 3), link.readFrame(1_000))
            assertContentEquals(byteArrayOf(9), link.readFrame(1_000))
        }

    @Test
    fun readTimesOutAndCloseEndsTheStream() =
        runBlocking<Unit> {
            val (a, b) = pair()
            assertFalse(assertFailsWith<IOException> { b.readFrame(50) } is EOFException)

            a.writeFrame(byteArrayOf(1))
            a.close()
            assertContentEquals(byteArrayOf(1), b.readFrame(1_000))
            assertFailsWith<EOFException> { b.readFrame(1_000) }
            assertFailsWith<EOFException> { b.readFrame(1_000) }
            assertFailsWith<IOException> { b.writeFrame(byteArrayOf(1)) }
        }

    @Test
    fun anOversizedFrameIsRejected() =
        runBlocking<Unit> {
            val link = RelayLink(sendBlob = { true }, onClosed = {})
            link.deliver(lengthDelimited(ByteArray(MAX_FRAME_BYTES + 1)))
            assertFailsWith<IOException> { link.readFrame(1_000) }
        }
}
