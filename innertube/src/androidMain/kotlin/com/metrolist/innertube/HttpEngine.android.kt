package com.metrolist.innertube

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.ProxyConfig
import io.ktor.client.engine.okhttp.OkHttp
import java.io.File
import java.util.concurrent.TimeUnit

internal actual fun createPlatformHttpClient(
    proxy: ProxyConfig?,
    proxyAuth: String?,
    block: HttpClientConfig<*>.() -> Unit,
): HttpClient =
    HttpClient(OkHttp) {
        block()

        engine {
            config {
                connectionPool(okhttp3.ConnectionPool(10, 5, TimeUnit.MINUTES))
                connectTimeout(30, TimeUnit.SECONDS)
                readTimeout(60, TimeUnit.SECONDS)
                writeTimeout(60, TimeUnit.SECONDS)
                protocols(listOf(okhttp3.Protocol.HTTP_2, okhttp3.Protocol.HTTP_1_1))
                retryOnConnectionFailure(true)
                cache(okhttp3.Cache(File(System.getProperty("java.io.tmpdir"), "http_cache"), 50L * 1024L * 1024L))
                proxy?.let(::proxy)
                proxyAuth?.let { auth ->
                    proxyAuthenticator { _, response ->
                        response.request
                            .newBuilder()
                            .header("Proxy-Authorization", auth)
                            .build()
                    }
                }
            }
        }
    }
