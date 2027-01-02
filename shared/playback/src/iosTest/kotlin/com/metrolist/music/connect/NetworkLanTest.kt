/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import platform.Network.nw_endpoint_create_host
import kotlin.test.Test
import kotlin.test.assertContentEquals

class NetworkLanTest {
    // Frames both ways over loopback: the send and receive paths through Network.framework, as Connect uses them.
    @Test
    fun framesRoundTripOverLoopback() =
        runBlocking {
            val lan = NetworkLan()
            val accepted = CompletableDeferred<ConnectLink>()
            try {
                withTimeout(15_000) {
                    val port = lan.listen { accepted.complete(it) }
                    val endpoint = NetworkEndpoint(nw_endpoint_create_host("127.0.0.1", port.toString()))
                    val client = lan.dial(endpoint, 5_000)
                    val server = accepted.await()

                    val hello = "hello".encodeToByteArray()
                    client.writeFrame(hello)
                    assertContentEquals(hello, server.readFrame(5_000))

                    val big = ByteArray(40_000) { (it % 251).toByte() }
                    server.writeFrame(big)
                    assertContentEquals(big, client.readFrame(5_000))

                    server.writeFrame(ByteArray(0))
                    assertContentEquals(ByteArray(0), client.readFrame(5_000))

                    client.close()
                    server.close()
                }
            } finally {
                lan.close()
            }
        }
}
