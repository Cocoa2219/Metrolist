/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets
import java.util.concurrent.TimeUnit

// The OkHttp engine ignores the plugin's ping interval, so it is set on the engine.
internal actual fun webSocketClient(
    pingIntervalMs: Long,
    connectTimeoutMs: Long,
): HttpClient =
    HttpClient(OkHttp) {
        engine {
            config {
                pingInterval(pingIntervalMs, TimeUnit.MILLISECONDS)
                connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
            }
        }
        install(WebSockets)
    }
