/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets

// URLSessionWebSocketTask answers the server's pings itself and the Darwin engine sends none.
internal actual fun webSocketClient(
    pingIntervalMs: Long,
    connectTimeoutMs: Long,
): HttpClient = HttpClient { install(WebSockets) }
