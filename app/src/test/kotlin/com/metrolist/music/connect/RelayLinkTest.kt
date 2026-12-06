package com.metrolist.music.connect

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.DataInputStream
import java.net.SocketTimeoutException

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
    fun eachFlushArrivesAsAStreamOnTheOtherSide() {
        val (a, b) = pair()
        a.output.write(byteArrayOf(1, 2, 3))
        a.output.write(4)
        a.output.flush()
        a.output.write(byteArrayOf(5, 6))
        a.output.flush()

        val read = ByteArray(6)
        DataInputStream(b.input).readFully(read)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6), read)
    }

    @Test
    fun readTimesOutAndCloseEndsTheStream() {
        val (a, b) = pair()
        b.readTimeoutMs = 50
        assertThrows(SocketTimeoutException::class.java) { b.input.read() }

        a.close()
        assertEquals(-1, b.input.read())
        assertEquals(-1, b.input.read())
    }
}
