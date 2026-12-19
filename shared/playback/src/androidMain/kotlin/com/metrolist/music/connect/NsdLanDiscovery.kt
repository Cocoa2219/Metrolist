/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import co.touchlab.kermit.Logger
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetSocketAddress
import kotlin.coroutines.resume

class NsdLanDiscovery(
    context: Context,
) : LanDiscovery {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val resolveMutex = Mutex()

    @Volatile private var ownId: String? = null

    @Volatile private var registration: NsdManager.RegistrationListener? = null

    override fun advertise(
        deviceId: String,
        name: String,
        port: Int,
    ) {
        ownId = deviceId
        val info =
            NsdServiceInfo().apply {
                serviceName = deviceId
                serviceType = CONNECT_SERVICE_TYPE
                this.port = port
                setAttribute("name", name)
            }
        val listener = registrationListener().also { registration = it }
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    override fun browse(): Flow<DiscoveryEvent> =
        callbackFlow {
            val listener =
                object : NsdManager.DiscoveryListener {
                    override fun onServiceFound(info: NsdServiceInfo) {
                        if (info.serviceName != ownId) launch { resolve(info)?.let { send(it) } }
                    }

                    override fun onServiceLost(info: NsdServiceInfo) {
                        trySend(DiscoveryEvent.Lost(info.serviceName))
                    }

                    override fun onDiscoveryStarted(serviceType: String) = Unit

                    override fun onDiscoveryStopped(serviceType: String) = Unit

                    override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                        Logger.w(tag = TAG) { "Discovery failed: $errorCode" }
                    }

                    override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
                }
            nsd.discoverServices(CONNECT_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            awaitClose { runCatching { nsd.stopServiceDiscovery(listener) } }
        }.buffer(Channel.UNLIMITED)

    override fun stop() {
        registration?.let { runCatching { nsd.unregisterService(it) } }
        registration = null
    }

    private fun registrationListener() =
        object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = Unit

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Logger.w(tag = TAG) { "Registration failed: $errorCode" }
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit

            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
        }

    // ponytail: resolveService is deprecated on API 34+ but still works; move to
    // registerServiceInfoCallback if it ever stops resolving.
    @Suppress("DEPRECATION")
    private suspend fun resolve(info: NsdServiceInfo): DiscoveryEvent.Found? {
        val resolved =
            resolveMutex.withLock {
                withTimeoutOrNull(RESOLVE_TIMEOUT_MS) {
                    suspendCancellableCoroutine<NsdServiceInfo?> { cont ->
                        nsd.resolveService(
                            info,
                            object : NsdManager.ResolveListener {
                                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                                    if (cont.isActive) cont.resume(null)
                                }

                                override fun onServiceResolved(info: NsdServiceInfo) {
                                    if (cont.isActive) cont.resume(info)
                                }
                            },
                        )
                    }
                }
            } ?: return null
        val host = resolved.host ?: return null
        val name = resolved.attributes["name"]?.decodeToString().orEmpty()
        return DiscoveryEvent.Found(resolved.serviceName, name, SocketEndpoint(InetSocketAddress(host, resolved.port)))
    }

    private companion object {
        const val TAG = "Connect"
        const val RESOLVE_TIMEOUT_MS = 10_000L
    }
}
