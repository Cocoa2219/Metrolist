/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import kotlinx.coroutines.flow.Flow

const val CONNECT_SERVICE_TYPE = "_metrolist._tcp"

/** Where a nearby device can be dialed. Only the [LanTransport] of the same platform can read it. */
interface LanEndpoint

sealed interface DiscoveryEvent {
    data class Found(
        val deviceId: String,
        val name: String,
        val endpoint: LanEndpoint,
    ) : DiscoveryEvent

    data class Lost(
        val deviceId: String,
    ) : DiscoveryEvent
}

/** Bonjour/DNS-SD for [CONNECT_SERVICE_TYPE]: the service name is the device id, the TXT record carries the name. */
interface LanDiscovery {
    fun advertise(
        deviceId: String,
        name: String,
        port: Int,
    )

    /** The other devices on the network, for as long as the flow is collected. */
    fun browse(): Flow<DiscoveryEvent>

    /** Withdraws what [advertise] registered. */
    fun stop()
}

interface LanTransport {
    /** Hands every incoming connection to [onAccept] until [close]; returns the port to advertise. */
    suspend fun listen(onAccept: (ConnectLink) -> Unit): Int

    /** Throws an [okio.IOException] when [endpoint] can't be reached within [timeoutMs]. */
    suspend fun dial(
        endpoint: LanEndpoint,
        timeoutMs: Long,
    ): ConnectLink

    fun close()
}
