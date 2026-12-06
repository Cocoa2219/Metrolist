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
import com.google.protobuf.ByteString
import com.google.protobuf.CodedInputStream
import com.metrolist.music.connect.proto.ConnectProto.DeviceInfo
import com.metrolist.music.connect.proto.ConnectProto.Frame
import com.metrolist.music.connect.proto.ConnectProto.GroupKeyUpdate
import com.metrolist.music.connect.proto.ConnectProto.Hello
import com.metrolist.music.connect.proto.ConnectProto.LinkChallenge
import com.metrolist.music.connect.proto.ConnectProto.LinkRequest
import com.metrolist.music.connect.proto.ConnectProto.LinkResult
import com.metrolist.music.connect.proto.ConnectProto.Message
import com.metrolist.music.connect.proto.ConnectProto.Ping
import com.metrolist.music.connect.proto.ConnectProto.Pong
import com.metrolist.music.connect.proto.ConnectProto.Unlinked
import com.metrolist.music.constants.ConnectDeviceNameKey
import com.metrolist.music.constants.ConnectEnabledKey
import com.metrolist.music.listentogether.ServerClock
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.get
import dagger.hilt.android.qualifiers.ApplicationContext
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
import timber.log.Timber
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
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
 * Finds other Metrolist devices on the local network, links them into one device group and keeps
 * an authenticated connection to every linked device that is online. Runs only while Connect is
 * enabled and [MusicService][com.metrolist.music.playback.MusicService] is alive.
 */
@Singleton
class ConnectManager
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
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

        @Volatile private var outgoingLinkSocket: Socket? = null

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
            send(peerId, Message.newBuilder().setPing(Ping.newBuilder().setClientTime(SystemClock.elapsedRealtime())).build())
        }

        init {
            scope.launch {
                publish()
                combine(serviceAlive, context.dataStore.data) { alive, prefs ->
                    if (alive && prefs[ConnectEnabledKey] == true) ownName(prefs[ConnectDeviceNameKey]) else null
                }.distinctUntilChanged().collectLatest { name -> if (name != null) runNetwork(name) }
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
            outgoingLinkSocket?.close()
            _linkPrompt.value = null
        }

        /** Removes [deviceId] and replaces the group key so it can no longer talk to the group. */
        fun unlink(deviceId: String) {
            scope.launch {
                val newKey = ConnectCrypto.randomBytes(32)
                sessions.remove(deviceId)?.run {
                    runCatching { send(Message.newBuilder().setUnlinked(Unlinked.getDefaultInstance()).build()) }
                    close()
                }
                val update =
                    Message.newBuilder()
                        .setGroupKeyUpdate(
                            GroupKeyUpdate.newBuilder()
                                .setGroupKey(ByteString.copyFrom(newKey))
                                .setRemovedDeviceId(deviceId),
                        ).build()
                sessions.values.forEach { runCatching { it.send(update) } }
                store.setGroupKey(newKey)
                store.setLinkedDevices(store.linkedDevices() - deviceId)
                needsRelink.remove(deviceId)
                publish()
            }
        }

        private fun ownName(stored: String?): String = stored?.trim()?.takeIf { it.isNotEmpty() } ?: Build.MODEL

        private suspend fun runNetwork(name: String) {
            val server = ServerSocket(0)
            val registration = registrationListener()
            val discovery = discoveryListener()
            scope.launch {
                while (!server.isClosed) {
                    val socket = runCatching { server.accept() }.getOrNull() ?: break
                    scope.launch { handle(socket, name, expectedPeer = null, initiateLink = false) }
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
                runCatching { nsd.stopServiceDiscovery(discovery) }
                runCatching { nsd.unregisterService(registration) }
                server.close()
                sessions.values.forEach(Session::close)
                cancelLink()
                nearby.clear()
                publish()
            }
        }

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
            if (sessions.containsKey(peerId) || peerId in connecting) return
            if (peerId !in store.linkedDevices()) return
            scope.launch { connect(peerId, initiateLink = false) }
        }

        private suspend fun connect(peerId: String, initiateLink: Boolean) {
            val address = nearby[peerId]?.address ?: return
            if (!connecting.add(peerId)) return
            val socket = Socket()
            try {
                socket.connect(address, CONNECT_TIMEOUT_MS)
            } catch (e: IOException) {
                Timber.tag(TAG).d(e, "Connect to $peerId failed")
                if (initiateLink) _linkFailures.tryEmit(LinkFailure(nearby[peerId]?.name.orEmpty().ifBlank { peerId }, reachable = false))
                socket.close()
                connecting.remove(peerId)
                return
            }
            if (initiateLink) outgoingLinkSocket = socket
            try {
                handle(socket, ownName(context.dataStore[ConnectDeviceNameKey]), peerId, initiateLink)
            } finally {
                connecting.remove(peerId)
                if (outgoingLinkSocket === socket) outgoingLinkSocket = null
            }
        }

        private suspend fun handle(
            socket: Socket,
            name: String,
            expectedPeer: String?,
            initiateLink: Boolean,
        ) {
            socket.use {
                try {
                    socket.soTimeout = HANDSHAKE_TIMEOUT_MS
                    val input = DataInputStream(socket.getInputStream().buffered())
                    val output = socket.getOutputStream().buffered()
                    val nonce = ConnectCrypto.randomBytes(32)
                    val groupKey = store.groupKey
                    val hint = groupKey?.let(ConnectCrypto::groupHint) ?: ByteArray(0)
                    output.writeFrame(
                        Frame.newBuilder().setHello(
                            Hello.newBuilder()
                                .setDeviceId(store.deviceId)
                                .setNonce(ByteString.copyFrom(nonce))
                                .setGroupHint(ByteString.copyFrom(hint)),
                        ).build(),
                    )
                    val hello = input.readFrame().takeIf(Frame::hasHello)?.hello ?: return
                    val peerId = hello.deviceId
                    if (peerId == store.deviceId || peerId.isEmpty() || (expectedPeer != null && peerId != expectedPeer)) return
                    val sameGroup =
                        groupKey != null && hint.isNotEmpty() &&
                            ConnectCrypto.constantTimeEquals(hint, hello.groupHint.toByteArray())
                    when {
                        sameGroup -> {
                            val key = ConnectCrypto.sessionKey(groupKey!!, nonce, hello.nonce.toByteArray())
                            runSession(socket, input, output, peerId, key, name, weDialed = expectedPeer != null)
                        }
                        else -> {
                            val linkedKey =
                                when {
                                    initiateLink -> requestLinkOver(socket, input, output, peerId, name)
                                    expectedPeer != null -> null.also { markNeedsRelink(peerId) }
                                    else -> approveLinkOver(input, output, peerId, name)
                                } ?: return
                            // Same socket, same fresh nonces: continue straight into the group session.
                            val key = ConnectCrypto.sessionKey(linkedKey, nonce, hello.nonce.toByteArray())
                            runSession(socket, input, output, peerId, key, name, weDialed = expectedPeer != null)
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
            socket: Socket,
            input: DataInputStream,
            output: OutputStream,
            peerId: String,
            key: ByteArray,
            name: String,
            weDialed: Boolean,
        ) {
            if (outgoingLinkSocket === socket) outgoingLinkSocket = null
            val outbound = if (store.deviceId < peerId) 0 else 1
            // Both ends apply the same rule, so if both dialed they keep the same connection.
            val session = Session(socket, output, key, outbound, preferred = weDialed == (store.deviceId < peerId))
            session.send(Message.newBuilder().setDeviceInfo(DeviceInfo.newBuilder().setName(name)).build())
            var inCounter = 0L

            fun readMessage(): Message {
                val frame = input.readFrame()
                if (!frame.hasSealed()) throw IOException("Expected sealed frame")
                return Message.parseFrom(ConnectCrypto.openFrame(key, 1 - outbound, inCounter++, frame.sealed.toByteArray()))
            }

            val first = readMessage()
            if (!first.hasDeviceInfo()) return
            // Pings every PING_INTERVAL_MS keep this from firing unless the peer is really gone.
            socket.soTimeout = KEEPALIVE_TIMEOUT_MS
            if (!session.preferred && sessions[peerId]?.preferred == true) return
            sessions.put(peerId, session)?.close()
            needsRelink.remove(peerId)
            store.setLinkedDevices(store.linkedDevices() + (peerId to first.deviceInfo.name))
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
                    when {
                        message.hasPing() -> {
                            val received = SystemClock.elapsedRealtime()
                            session.send(
                                Message.newBuilder().setPong(
                                    Pong.newBuilder()
                                        .setClientTime(message.ping.clientTime)
                                        .setReceiveTime(received)
                                        .setSendTime(SystemClock.elapsedRealtime()),
                                ).build(),
                            )
                            continue
                        }
                        message.hasPong() -> {
                            message.pong.run { session.clock.recordPong(clientTime, receiveTime, sendTime) }
                            continue
                        }
                        message.hasDeviceInfo() ->
                            store.setLinkedDevices(store.linkedDevices() + (peerId to message.deviceInfo.name))
                        message.hasGroupKeyUpdate() -> {
                            val removed = message.groupKeyUpdate.removedDeviceId
                            store.setGroupKey(message.groupKeyUpdate.groupKey.toByteArray())
                            store.setLinkedDevices(store.linkedDevices() - removed)
                            sessions.remove(removed)?.close()
                        }
                        message.hasUnlinked() -> {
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
            val frame = runCatching { input.readFrame() }.getOrNull()
            if (frame == null || !frame.hasLinkRequest()) {
                markNeedsRelink(peerId)
                return null
            }
            val request = frame.linkRequest
            val rejected = Frame.newBuilder().setLinkResult(LinkResult.newBuilder().setAccepted(false)).build()
            if ((linkCooldownUntil[peerId] ?: 0L) > System.currentTimeMillis()) {
                output.writeFrame(rejected)
                return null
            }
            val keyPair = ConnectCrypto.newKeyPair()
            val ownPublic = keyPair.public.encoded
            val secret = ConnectCrypto.agree(keyPair, request.publicKey.toByteArray())
            val prompt =
                LinkPrompt(
                    deviceId = peerId,
                    deviceName = request.deviceName.ifBlank { peerId },
                    code = ConnectCrypto.linkCode(secret, ownPublic, request.publicKey.toByteArray()),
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
                        Frame.newBuilder().setLinkChallenge(
                            LinkChallenge.newBuilder().setPublicKey(ByteString.copyFrom(ownPublic)).setDeviceName(name),
                        ).build(),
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
                Frame.newBuilder().setLinkResult(
                    LinkResult.newBuilder()
                        .setAccepted(true)
                        .setSealedGroupKey(ByteString.copyFrom(ConnectCrypto.seal(ConnectCrypto.linkKey(secret), groupKey))),
                ).build(),
            )
            return groupKey
        }

        private fun requestLinkOver(
            socket: Socket,
            input: DataInputStream,
            output: OutputStream,
            peerId: String,
            name: String,
        ): ByteArray? {
            val keyPair = ConnectCrypto.newKeyPair()
            val ownPublic = keyPair.public.encoded
            output.writeFrame(
                Frame.newBuilder().setLinkRequest(
                    LinkRequest.newBuilder().setPublicKey(ByteString.copyFrom(ownPublic)).setDeviceName(name),
                ).build(),
            )
            val reply = input.readFrame()
            if (!reply.hasLinkChallenge()) {
                _linkFailures.tryEmit(LinkFailure(nearby[peerId]?.name.orEmpty().ifBlank { peerId }, reachable = true))
                return null
            }
            val challenge = reply.linkChallenge
            val secret = ConnectCrypto.agree(keyPair, challenge.publicKey.toByteArray())
            val peerName = challenge.deviceName.ifBlank { peerId }
            val prompt =
                LinkPrompt(
                    deviceId = peerId,
                    deviceName = peerName,
                    code = ConnectCrypto.linkCode(secret, ownPublic, challenge.publicKey.toByteArray()),
                    incoming = false,
                )
            if (!_linkPrompt.compareAndSet(null, prompt)) return null
            val result =
                try {
                    socket.soTimeout = LINK_TIMEOUT_MS + HANDSHAKE_TIMEOUT_MS
                    input.readFrame().takeIf(Frame::hasLinkResult)?.linkResult
                } finally {
                    _linkPrompt.compareAndSet(prompt, null)
                }
            if (result == null || !result.accepted) {
                if (result != null) _linkFailures.tryEmit(LinkFailure(peerName, reachable = true))
                return null
            }
            val groupKey = ConnectCrypto.open(ConnectCrypto.linkKey(secret), result.sealedGroupKey.toByteArray())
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
                nearby.filterKeys { it !in linked }.map { (id, device) ->
                    ConnectDevice(id, device.name.ifBlank { id }, linked = false, online = true, needsRelink = false)
                }
        }

        private class Session(
            private val socket: Socket,
            private val output: OutputStream,
            private val key: ByteArray,
            private val direction: Int,
            val preferred: Boolean,
        ) {
            private var counter = 0L
            val clock = ServerClock(SystemClock::elapsedRealtime)

            fun send(message: Message) =
                synchronized(output) {
                    val sealed = ConnectCrypto.sealFrame(key, direction, counter++, message.toByteArray())
                    output.writeFrame(Frame.newBuilder().setSealed(ByteString.copyFrom(sealed)).build())
                }

            fun close() = runCatching { socket.close() }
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
                val first = read()
                if (first == -1) throw EOFException()
                val size = CodedInputStream.readRawVarint32(first, this)
                if (size !in 0..MAX_FRAME_BYTES) throw IOException("Frame too large: $size")
                return Frame.parseFrom(ByteArray(size).also(::readFully))
            }

            private fun OutputStream.writeFrame(frame: Frame) =
                synchronized(this) {
                    frame.writeDelimitedTo(this)
                    flush()
                }
        }
    }
