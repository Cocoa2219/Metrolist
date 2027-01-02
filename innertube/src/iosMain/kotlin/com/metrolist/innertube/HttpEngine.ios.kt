package com.metrolist.innertube

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.ProxyConfig
import io.ktor.client.engine.darwin.Darwin

internal actual fun createPlatformHttpClient(
    proxy: ProxyConfig?,
    proxyAuth: String?,
    block: HttpClientConfig<*>.() -> Unit,
): HttpClient =
    HttpClient(Darwin) {
        block()

        engine {
            // ponytail: proxyAuth is ignored, NSURLSession takes proxy credentials from the keychain;
            // add a challenge handler if authenticated proxies are wanted on iOS.
            this.proxy = proxy
        }
    }
