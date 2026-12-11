/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.SystemClock
import com.metrolist.music.connect.proto.DeviceInfo
import com.metrolist.music.connect.proto.Frame
import com.metrolist.music.connect.proto.GroupKeyUpdate
import com.metrolist.music.connect.proto.Hello
import com.metrolist.music.connect.proto.LinkChallenge
import com.metrolist.music.connect.proto.LinkRequest
import com.metrolist.music.connect.proto.LinkResult
import com.metrolist.music.connect.proto.Message
import com.metrolist.music.connect.proto.Ping
import com.metrolist.music.connect.proto.Pong
import com.metrolist.music.connect.proto.Unlinked
import com.metrolist.music.constants.ConnectDeviceNameKey
import com.metrolist.music.R
import com.metrolist.music.constants.ConnectEnabledKey
import com.metrolist.music.constants.ConnectRelayEnabledKey
import com.metrolist.music.constants.ConnectRelayUrlKey
import com.metrolist.music.constants.DataSyncIdKey
import com.metrolist.music.listentogether.ServerClock
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.get
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import com.squareup.wire.ProtoAdapter
import com.squareup.wire.ProtoWriter
import okio.Buffer
import okio.ByteString.Companion.toByteString
import timber.log.Timber
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

data class ConnectDevice(
    val id: String,
    val name: String,
    val linked: Boolean,
    val online: Boolean,
    val needsRelink: Boolean,
)

/** A link in progress. [incoming]: this device approves; otherwise it waits for the other one. */
data class LinkPrompt(
    val deviceId: String,
    val deviceName: String,
    val code: String,
    val incoming: Boolean,
)

/** A link this device asked for didn't happen. [reachable] false: no connection could be opened. */
data class LinkFailure(
    val deviceName: String,
    val reachable: Boolean,
)

/**
 * Finds other Metrolist devices on the local network (and, if enabled, through a self-hosted relay
 * for devices on the same YouTube account), links them into one device group and keeps an
 * authenticated connection to every linked device that is online. Runs only while Connect is
 * enabled and [MusicService][com.metrolist.music.playback.MusicService] is alive.
 */
class ConnectManager(
        private val context: Context,
    ) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val nsd = context.getSystemService(NsdManager::class.java)
        private val store by lazy { ConnectStore(context) }

        private val _devices = MutableStateFlow<List<ConnectDevice>>(emptyList())
        val devices: StateFlow<List<ConnectDevice>> = _devices.asStateFlow()

        private val _linkPrompt = MutableStateFlow<LinkPrompt?>(null)
        val linkPrompt: StateFlow<LinkPrompt?> = _linkPrompt.asStateFlow()

        private val _linkFailures = MutableSharedFlow<LinkFailure>(extraBufferCapacity = 1)
        val linkFailures: SharedFlow<LinkFailure> = _linkFailures.asSharedFlow()

        private class Nearby(val address: InetSocketAddress, val name: String)

        private val nearby = ConcurrentHashMap<String, Nearby>()
        private val sessions = ConcurrentHashMap<String, Session>()
        private val connecting = ConcurrentHashMap.newKeySet<String>()
        private val needsRelink = ConcurrentHashMap.newKeySet<String>()
        private val linkCooldownUntil = ConcurrentHashMap<String, Long>()
        private val resolveMutex = Mutex()
        private val sendDispatcher = Dispatchers.IO.limitedParallelism(1)

        @Volatile private var linkDecision: CompletableDeferred<Boolean>? = null

        @Volatile private var outgoingLink: ConnectLink? = null

        @Volatile private var relay: RelayClient? = null
        private val relayPeers = ConcurrentHashMap.newKeySet<String>()
        private val relayLinks = ConcurrentHashMap<String, RelayLink>()

        private data class Config(
            val name: String,
            val relayUrl: String?,
            val dataSyncId: String?,
        )

        private val serviceAlive = MutableStateFlow(false)

        /** Receives everything a linked device sends beyond linking and keepalive. */
        interface Listener {
            fun onPeerConnected(peerId: String)

            fun onPeerDisconnected(peerId: String)

            fun onMessage(peerId: String, message: Message)
        }

        @Volatile var listener: Listener? = null

        val ownId: String get() = store.deviceId

        val connectedPeers: Set<String> get() = sessions.keys.toSet()

        /** Sends in call order on a background thread, so it is safe from the main thread. */
        fun send(peerId: String, message: Message) {
            scope.launch(sendDispatcher) { sessions[peerId]?.let { runCatching { it.send(message) } } }
        }

        fun broadcast(message: Message) = sessions.keys.forEach { send(it, message) }

        /** Maps this device's elapsedRealtime to [peerId]'s, once a few pings have been answered. */
        internal fun peerClock(peerId: String): ServerClock? = sessions[peerId]?.clock

        fun ping(peerId: String) {
            send(peerId, Message(ping = Ping(client_time = SystemClock.elapsedRealtime())))
        }

        init {
            scope.launch {
                publish()
                combine(serviceAlive, context.dataStore.data) { alive, prefs ->
                    if (!alive || prefs[ConnectEnabledKey] != true) return@combine null
                    Config(
                        name = ownName(prefs[ConnectDeviceNameKey]),
                        relayUrl =
                            prefs[ConnectRelayUrlKey]?.trim()
                                ?.takeIf { prefs[ConnectRelayEnabledKey] == true && (it.startsWith("wss://") || it.startsWith("ws://")) },
                        dataSyncId = prefs[DataSyncIdKey]?.takeIf(String::isNotBlank),
                    )
                }.distinctUntilChanged().collectLatest { config -> if (config != null) runNetwork(config) }
            }
        }

        /** Called by MusicService so Connect is only reachable while the app is open or playing. */
        fun attach() {
            serviceAlive.value = true
        }

        fun detach() {
            serviceAlive.value = false
        }

        fun requestLink(deviceId: String) {
            if (_linkPrompt.value != null || deviceId in connecting) return
            scope.launch { connect(deviceId, initiateLink = true) }
        }

        fun confirmLink() {
            linkDecision?.complete(true)
        }

        fun cancelLink() {
            linkDecision?.complete(false)
            outgoingLink?.close()
            _linkPrompt.value = null
        }

        /** Removes [deviceId] and replaces the group key so it can no longer talk to the group. */
        fun unlink(deviceId: String) {
            scope.launch {
                val newKey = ConnectCrypto.randomBytes(32)
                sessions.remove(deviceId)?.run {
                    runCatching { send(Message(unlinked = Unlinked())) }
                    close()
                }
                val update =
                    Message(group_key_update = GroupKeyUpdate(group_key = newKey.toByteString(), removed_device_id = deviceId))
                sessions.values.forEach { runCatching { it.send(update) } }
                store.setGroupKey(newKey)
                store.setLinkedDevices(store.linkedDevices() - deviceId)
                needsRelink.remove(deviceId)
                publish()
            }
        }

        private fun ownName(stored: String?): String = stored?.trim()?.takeIf { it.isNotEmpty() } ?: Build.MODEL

        private suspend fun runNetwork(config: Config) {
            val name = config.name
            val relayJob = if (config.relayUrl != null && config.dataSyncId != null) startRelay(config) else null
            val server = ServerSocket(0)
            val registration = registrationListener()
            val discovery = discoveryListener()
            scope.launch {
                while (!server.isClosed) {
                    val socket = runCatching { server.accept() }.getOrNull() ?: break
                    scope.launch { handle(SocketLink(socket), name, expectedPeer = null, initiateLink = false) }
                }
            }
            try {
                val info =
                    NsdServiceInfo().apply {
                        serviceName = store.deviceId
                        serviceType = SERVICE_TYPE
                        port = server.localPort
                        setAttribute("name", name)
                    }
                nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration)
                nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery)
                awaitCancellation()
            } finally {
                relayJob?.cancel()
                runCatching { nsd.stopServiceDiscovery(discovery) }
                runCatching { nsd.unregisterService(registration) }
                server.close()
                sessions.values.forEach(Session::close)
                cancelLink()
                nearby.clear()
                publish()
            }
        }

        private fun startRelay(config: Config) =
            scope.launch {
                val client =
                    RelayClient(
                        url = config.relayUrl!!,
                        roomId = RelayClient.roomId(config.dataSyncId!!),
                        deviceId = store.deviceId,
                        onJoined = { peerId ->
                            if (peerId != store.deviceId) {
                                relayPeers.add(peerId)
                                publish()
                                connectIfLinked(peerId)
                            }
                        },
                        onLeft = { peerId ->
                            relayPeers.remove(peerId)
                            relayLinks[peerId]?.deliver(ByteArray(0))
                            publish()
                        },
                        onDeliver = { from, blob ->
                            val existing = relayLinks[from]
                            when {
                                existing != null -> existing.deliver(blob)
                                blob.isNotEmpty() -> {
                                    // A peer opened a stream to us: answer it like an accepted socket.
                                    val link = newRelayLink(from)
                                    val raced = relayLinks.putIfAbsent(from, link)
                                    if (raced != null) {
                                        raced.deliver(blob)
                                    } else {
                                        link.deliver(blob)
                                        scope.launch { handle(link, config.name, expectedPeer = null, initiateLink = false) }
                                    }
                                }
                            }
                        },
                        onDisconnected = {
                            relayPeers.clear()
                            relayLinks.values.toList().forEach { it.deliver(ByteArray(0)) }
                            publish()
                        },
                    )
                relay = client
                try {
                    client.run()
                } finally {
                    relay = null
                    relayPeers.clear()
                    relayLinks.values.toList().forEach(RelayLink::close)
                    publish()
                }
            }

        private fun newRelayLink(peerId: String): RelayLink =
            RelayLink(
                sendBlob = { blob -> relay?.send(peerId, blob) ?: false },
                onClosed = { link -> relayLinks.remove(peerId, link) },
            )

        private fun discoveryListener() =
            object : NsdManager.DiscoveryListener {
                override fun onServiceFound(info: NsdServiceInfo) {
                    if (info.serviceName != store.deviceId) scope.launch { resolve(info) }
                }

                override fun onServiceLost(info: NsdServiceInfo) {
                    nearby.remove(info.serviceName)
                    sessions[info.serviceName]?.close()
                    publish()
                }

                override fun onDiscoveryStarted(serviceType: String) = Unit

                override fun onDiscoveryStopped(serviceType: String) = Unit

                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    Timber.tag(TAG).w("Discovery failed: $errorCode")
                }

                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            }

        private fun registrationListener() =
            object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) = Unit

                override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                    Timber.tag(TAG).w("Registration failed: $errorCode")
                }

                override fun onServiceUnregistered(info: NsdServiceInfo) = Unit

                override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
            }

        // ponytail: resolveService is deprecated on API 34+ but still works; move to
        // registerServiceInfoCallback if it ever stops resolving.
        @Suppress("DEPRECATION")
        private suspend fun resolve(info: NsdServiceInfo) {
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
                } ?: return
            val host = resolved.host ?: return
            val name = resolved.attributes["name"]?.decodeToString().orEmpty()
            nearby[resolved.serviceName] = Nearby(InetSocketAddress(host, resolved.port), name)
            publish()
            connectIfLinked(resolved.serviceName)
        }

        /**
         * Either side dials as soon as it sees a linked peer, because discovery can be one-way
         * (e.g. WSA or emulators don't receive multicast). Duplicates are settled in [runSession].
         */
        private fun connectIfLinked(peerId: String) {
            // A relay session is replaced as soon as the peer is reachable on the local network.
            val existing = sessions[peerId]
            if (existing != null && (!existing.viaRelay || nearby[peerId] == null)) return
            if (peerId in connecting) return
            if (peerId !in store.linkedDevices()) return
            scope.launch { connect(peerId, initiateLink = false) }
        }

        private suspend fun connect(peerId: String, initiateLink: Boolean) {
            val address = nearby[peerId]?.address
            if (address == null && peerId !in relayPeers) return
            if (!connecting.add(peerId)) return
            val link: ConnectLink
            if (address != null) {
                val socket = Socket()
                try {
                    socket.connect(address, CONNECT_TIMEOUT_MS)
                } catch (e: IOException) {
                    Timber.tag(TAG).d(e, "Connect to $peerId failed")
                    if (initiateLink) _linkFailures.tryEmit(LinkFailure(displayName(peerId), reachable = false))
                    socket.close()
                    connecting.remove(peerId)
                    return
                }
                link = SocketLink(socket)
            } else {
                val relayLink = newRelayLink(peerId)
                if (relayLinks.putIfAbsent(peerId, relayLink) != null) {
                    connecting.remove(peerId)
                    return
                }
                link = relayLink
            }
            if (initiateLink) outgoingLink = link
            try {
                handle(link, ownName(context.dataStore[ConnectDeviceNameKey]), peerId, initiateLink)
            } finally {
                connecting.remove(peerId)
                if (outgoingLink === link) outgoingLink = null
            }
        }

        private fun displayName(peerId: String): String =
            nearby[peerId]?.name?.takeIf(String::isNotBlank)
                ?: store.linkedDevices()[peerId]
                ?: context.getString(R.string.connect_unknown_device, peerId.take(4))

        private suspend fun handle(
            link: ConnectLink,
            name: String,
            expectedPeer: String?,
            initiateLink: Boolean,
        ) {
            link.use {
                try {
                    link.readTimeoutMs = HANDSHAKE_TIMEOUT_MS
                    val input = DataInputStream(link.input.buffered())
                    val output = link.output.buffered()
                    val nonce = ConnectCrypto.randomBytes(32)
                    val groupKey = store.groupKey
                    val hint = groupKey?.let(ConnectCrypto::groupHint) ?: ByteArray(0)
                    output.writeFrame(
                        Frame(hello = Hello(device_id = store.deviceId, nonce = nonce.toByteString(), group_hint = hint.toByteString())),
                    )
                    val hello = input.readFrame().hello ?: return
                    val peerId = hello.device_id
                    if (peerId == store.deviceId || peerId.isEmpty() || (expectedPeer != null && peerId != expectedPeer)) return
                    val sameGroup =
                        groupKey != null && hint.isNotEmpty() &&
                            ConnectCrypto.constantTimeEquals(hint, hello.group_hint.toByteArray())
                    when {
                        sameGroup -> {
                            val key = ConnectCrypto.sessionKey(groupKey!!, nonce, hello.nonce.toByteArray())
                            runSession(link, input, output, peerId, key, name, weDialed = expectedPeer != null)
                        }
                        else -> {
                            val linkedKey =
                                when {
                                    initiateLink -> requestLinkOver(link, input, output, peerId, name)
                                    expectedPeer != null -> null.also { markNeedsRelink(peerId) }
                                    else -> approveLinkOver(input, output, peerId, name)
                                } ?: return
                            // Same link, same fresh nonces: continue straight into the group session.
                            val key = ConnectCrypto.sessionKey(linkedKey, nonce, hello.nonce.toByteArray())
                            runSession(link, input, output, peerId, key, name, weDialed = expectedPeer != null)
                        }
                    }
                } catch (e: IOException) {
                    Timber.tag(TAG).d(e, "Connection closed")
                } catch (e: java.security.GeneralSecurityException) {
                    Timber.tag(TAG).w(e, "Connect authentication failed")
                }
            }
        }

        private fun markNeedsRelink(peerId: String) {
            if (peerId in store.linkedDevices()) {
                needsRelink.add(peerId)
                publish()
            }
        }

        private fun runSession(
            link: ConnectLink,
            input: DataInputStream,
            output: OutputStream,
            peerId: String,
            key: ByteArray,
            name: String,
            weDialed: Boolean,
        ) {
            if (outgoingLink === link) outgoingLink = null
            val outbound = if (store.deviceId < peerId) 0 else 1
            // Both ends apply the same rule, so if both dialed they keep the same connection.
            val session = Session(link, output, key, outbound, preferred = weDialed == (store.deviceId < peerId))
            session.send(Message(device_info = DeviceInfo(name = name)))
            var inCounter = 0L

            fun readMessage(): Message {
                val sealed = input.readFrame().sealed_ ?: throw IOException("Expected sealed frame")
                return Message.ADAPTER.decodeOrIo(ConnectCrypto.openFrame(key, 1 - outbound, inCounter++, sealed.toByteArray()))
            }

            val firstInfo = readMessage().device_info ?: return
            // Pings every PING_INTERVAL_MS keep this from firing unless the peer is really gone.
            link.readTimeoutMs = KEEPALIVE_TIMEOUT_MS
            val existing = sessions[peerId]
            // Local network beats relay; between equals both ends keep the same preferred connection.
            if (existing != null && !existing.viaRelay && session.viaRelay) return
            if (existing != null && existing.viaRelay == session.viaRelay && !session.preferred && existing.preferred) return
            sessions.put(peerId, session)?.close()
            needsRelink.remove(peerId)
            store.setLinkedDevices(store.linkedDevices() + (peerId to firstInfo.name))
            publish()
            val pinger =
                scope.launch {
                    while (true) {
                        ping(peerId)
                        delay(PING_INTERVAL_MS)
                    }
                }
            listener?.onPeerConnected(peerId)
            try {
                while (true) {
                    val message = readMessage()
                    val ping = message.ping
                    val pong = message.pong
                    val deviceInfo = message.device_info
                    val keyUpdate = message.group_key_update
                    when {
                        ping != null -> {
                            val received = SystemClock.elapsedRealtime()
                            session.send(
                                Message(
                                    pong =
                                        Pong(
                                            client_time = ping.client_time,
                                            receive_time = received,
                                            send_time = SystemClock.elapsedRealtime(),
                                        ),
                                ),
                            )
                            continue
                        }
                        pong != null -> {
                            session.clock.recordPong(pong.client_time, pong.receive_time, pong.send_time)
                            continue
                        }
                        deviceInfo != null ->
                            store.setLinkedDevices(store.linkedDevices() + (peerId to deviceInfo.name))
                        keyUpdate != null -> {
                            val removed = keyUpdate.removed_device_id
                            store.setGroupKey(keyUpdate.group_key.toByteArray())
                            store.setLinkedDevices(store.linkedDevices() - removed)
                            sessions.remove(removed)?.close()
                        }
                        message.unlinked != null -> {
                            store.setGroupKey(null)
                            store.setLinkedDevices(emptyMap())
                            sessions.values.forEach(Session::close)
                            return
                        }
                        else -> {
                            listener?.onMessage(peerId, message)
                            continue
                        }
                    }
                    publish()
                }
            } finally {
                pinger.cancel()
                if (sessions.remove(peerId, session)) listener?.onPeerDisconnected(peerId)
                publish()
            }
        }

        private suspend fun approveLinkOver(
            input: DataInputStream,
            output: OutputStream,
            peerId: String,
            name: String,
        ): ByteArray? {
            val request = runCatching { input.readFrame() }.getOrNull()?.link_request
            if (request == null) {
                markNeedsRelink(peerId)
                return null
            }
            val rejected = Frame(link_result = LinkResult(accepted = false))
            if ((linkCooldownUntil[peerId] ?: 0L) > System.currentTimeMillis()) {
                output.writeFrame(rejected)
                return null
            }
            val keyPair = ConnectCrypto.newKeyPair()
            val ownPublic = keyPair.public.encoded
            val secret = ConnectCrypto.agree(keyPair, request.public_key.toByteArray())
            val prompt =
                LinkPrompt(
                    deviceId = peerId,
                    deviceName = request.device_name.ifBlank { peerId },
                    code = ConnectCrypto.linkCode(secret, ownPublic, request.public_key.toByteArray()),
                    incoming = true,
                )
            if (!_linkPrompt.compareAndSet(null, prompt)) {
                output.writeFrame(rejected)
                return null
            }
            val decision = CompletableDeferred<Boolean>().also { linkDecision = it }
            val accepted =
                try {
                    output.writeFrame(
                        Frame(link_challenge = LinkChallenge(public_key = ownPublic.toByteString(), device_name = name)),
                    )
                    withTimeoutOrNull(LINK_TIMEOUT_MS.toLong()) { decision.await() } ?: false
                } finally {
                    linkDecision = null
                    _linkPrompt.compareAndSet(prompt, null)
                }
            if (!accepted) {
                linkCooldownUntil[peerId] = System.currentTimeMillis() + LINK_COOLDOWN_MS
                output.writeFrame(rejected)
                return null
            }
            val groupKey = store.groupKey ?: ConnectCrypto.randomBytes(32).also(store::setGroupKey)
            output.writeFrame(
                Frame(
                    link_result =
                        LinkResult(
                            accepted = true,
                            sealed_group_key = ConnectCrypto.seal(ConnectCrypto.linkKey(secret), groupKey).toByteString(),
                        ),
                ),
            )
            return groupKey
        }

        private fun requestLinkOver(
            link: ConnectLink,
            input: DataInputStream,
            output: OutputStream,
            peerId: String,
            name: String,
        ): ByteArray? {
            val keyPair = ConnectCrypto.newKeyPair()
            val ownPublic = keyPair.public.encoded
            output.writeFrame(
                Frame(link_request = LinkRequest(public_key = ownPublic.toByteString(), device_name = name)),
            )
            val challenge = input.readFrame().link_challenge
            if (challenge == null) {
                _linkFailures.tryEmit(LinkFailure(displayName(peerId), reachable = true))
                return null
            }
            val secret = ConnectCrypto.agree(keyPair, challenge.public_key.toByteArray())
            val peerName = challenge.device_name.ifBlank { peerId }
            val prompt =
                LinkPrompt(
                    deviceId = peerId,
                    deviceName = peerName,
                    code = ConnectCrypto.linkCode(secret, ownPublic, challenge.public_key.toByteArray()),
                    incoming = false,
                )
            if (!_linkPrompt.compareAndSet(null, prompt)) return null
            val result =
                try {
                    link.readTimeoutMs = LINK_TIMEOUT_MS + HANDSHAKE_TIMEOUT_MS
                    input.readFrame().link_result
                } finally {
                    _linkPrompt.compareAndSet(prompt, null)
                }
            if (result == null || !result.accepted) {
                if (result != null) _linkFailures.tryEmit(LinkFailure(peerName, reachable = true))
                return null
            }
            val groupKey = ConnectCrypto.open(ConnectCrypto.linkKey(secret), result.sealed_group_key.toByteArray())
            // Joining a group replaces any previous one; devices from the old group will need relinking.
            sessions.values.forEach(Session::close)
            store.setGroupKey(groupKey)
            store.setLinkedDevices(emptyMap())
            needsRelink.clear()
            return groupKey
        }

        private fun publish() {
            val linked = store.linkedDevices()
            _devices.value =
                linked.map { (id, name) ->
                    ConnectDevice(
                        id = id,
                        name = nearby[id]?.name?.takeIf(String::isNotBlank) ?: name,
                        linked = true,
                        online = sessions.containsKey(id),
                        needsRelink = id in needsRelink,
                    )
                } +
                (nearby.keys + relayPeers).filter { it !in linked }.distinct().map { id ->
                    ConnectDevice(id, displayName(id), linked = false, online = true, needsRelink = false)
                }
        }

        private class Session(
            private val link: ConnectLink,
            private val output: OutputStream,
            private val key: ByteArray,
            private val direction: Int,
            val preferred: Boolean,
        ) {
            private var counter = 0L
            val clock = ServerClock(SystemClock::elapsedRealtime)

            fun send(message: Message) =
                synchronized(output) {
                    val sealed = ConnectCrypto.sealFrame(key, direction, counter++, message.encode())
                    output.writeFrame(Frame(sealed_ = sealed.toByteString()))
                }

            val viaRelay: Boolean get() = link.viaRelay

            fun close() = runCatching { link.close() }
        }

        companion object {
            private const val TAG = "Connect"
            private const val SERVICE_TYPE = "_metrolist._tcp"
            private const val MAX_FRAME_BYTES = 64 * 1024
            private const val CONNECT_TIMEOUT_MS = 5_000
            private const val HANDSHAKE_TIMEOUT_MS = 15_000
            private const val RESOLVE_TIMEOUT_MS = 10_000L
            private const val LINK_TIMEOUT_MS = 60_000
            private const val LINK_COOLDOWN_MS = 30_000L
            private const val PING_INTERVAL_MS = 20_000L
            private const val KEEPALIVE_TIMEOUT_MS = 60_000

            private fun DataInputStream.readFrame(): Frame {
                var size = 0
                var shift = 0
                while (true) {
                    val byte = read()
                    if (byte == -1) throw EOFException()
                    size = size or ((byte and 0x7F) shl shift)
                    if (byte and 0x80 == 0) break
                    shift += 7
                    if (shift > 28) throw IOException("Malformed frame length")
                }
                if (size !in 0..MAX_FRAME_BYTES) throw IOException("Frame too large: $size")
                return Frame.ADAPTER.decodeOrIo(ByteArray(size).also(::readFully))
            }

            // Wire throws IllegalArgumentException for a message that sets two members of a oneof.
            private fun <T> ProtoAdapter<T>.decodeOrIo(bytes: ByteArray): T =
                try {
                    decode(bytes)
                } catch (e: IllegalArgumentException) {
                    throw IOException(e)
                }

            private fun OutputStream.writeFrame(frame: Frame) =
                synchronized(this) {
                    val body = frame.encode()
                    Buffer().also { ProtoWriter(it).writeVarint32(body.size) }.write(body).writeTo(this)
                    flush()
                }
        }
    }
