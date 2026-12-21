/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.toCValues
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okio.IOException
import platform.Foundation.NSData
import platform.Network.nw_advertise_descriptor_create_bonjour_service
import platform.Network.nw_advertise_descriptor_set_txt_record_object
import platform.Network.nw_browse_descriptor_create_bonjour_service
import platform.Network.nw_browse_descriptor_set_include_txt_record
import platform.Network.nw_browse_result_change_result_added
import platform.Network.nw_browse_result_change_result_removed
import platform.Network.nw_browse_result_change_txt_record_changed
import platform.Network.nw_browse_result_copy_endpoint
import platform.Network.nw_browse_result_copy_txt_record_object
import platform.Network.nw_browse_result_get_changes
import platform.Network.nw_browser_cancel
import platform.Network.nw_browser_create
import platform.Network.nw_browser_set_browse_results_changed_handler
import platform.Network.nw_browser_set_queue
import platform.Network.nw_browser_start
import platform.Network.nw_connection_cancel
import platform.Network.nw_connection_create
import platform.Network.nw_connection_receive
import platform.Network.nw_connection_send
import platform.Network.nw_connection_set_queue
import platform.Network.nw_connection_set_state_changed_handler
import platform.Network.nw_connection_start
import platform.Network.nw_connection_state_cancelled
import platform.Network.nw_connection_state_failed
import platform.Network.nw_connection_state_ready
import platform.Network.nw_connection_t
import platform.Network.nw_content_context_create
import platform.Network.nw_endpoint_get_bonjour_service_name
import platform.Network.nw_endpoint_t
import platform.Network.nw_listener_cancel
import platform.Network.nw_listener_create
import platform.Network.nw_listener_get_port
import platform.Network.nw_listener_set_advertise_descriptor
import platform.Network.nw_listener_set_new_connection_handler
import platform.Network.nw_listener_set_queue
import platform.Network.nw_listener_set_state_changed_handler
import platform.Network.nw_listener_start
import platform.Network.nw_listener_state_cancelled
import platform.Network.nw_listener_state_failed
import platform.Network.nw_listener_state_ready
import platform.Network.nw_listener_t
import platform.Network.nw_parameters_copy_default_protocol_stack
import platform.Network.nw_parameters_create
import platform.Network.nw_parameters_t
import platform.Network.nw_protocol_stack_set_transport_protocol
import platform.Network.nw_tcp_create_options
import platform.Network.nw_txt_record_access_key
import platform.Network.nw_txt_record_create_dictionary
import platform.Network.nw_txt_record_find_key_non_empty_value
import platform.Network.nw_txt_record_set_key
import platform.darwin.NSObject
import platform.darwin.dispatch_data_create
import platform.darwin.dispatch_queue_create
import kotlin.concurrent.Volatile
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private val queue = dispatch_queue_create("com.metrolist.music.connect", null)

// Plain TCP, as on Android. Built by hand because nw_parameters_create_secure_tcp recognises its
// "no TLS" constant by block identity, which does not survive the trip through Kotlin.
private fun tcpParameters(): nw_parameters_t =
    nw_parameters_create().also {
        nw_protocol_stack_set_transport_protocol(nw_parameters_copy_default_protocol_stack(it), nw_tcp_create_options())
    }

private fun <T> CancellableContinuation<T>.resumeIfActive(value: T) {
    if (isActive) resume(value)
}

private fun CancellableContinuation<*>.failIfActive(message: String) {
    if (isActive) resumeWithException(IOException(message))
}

/** A Bonjour service; the system resolves it when [NetworkLan.dial] connects. */
class NetworkEndpoint(
    internal val endpoint: nw_endpoint_t,
) : LanEndpoint

class NetworkLink(
    private val connection: nw_connection_t,
) : ConnectLink {
    override val viaRelay = false

    override suspend fun readFrame(timeoutMs: Long): ByteArray =
        withTimeoutOrNull(timeoutMs) {
            var size = 0
            var shift = 0
            while (true) {
                val byte = receive(1)[0].toInt()
                size = size or ((byte and 0x7F) shl shift)
                if (byte and 0x80 == 0) break
                shift += 7
                if (shift > 28) throw IOException("Malformed frame length")
            }
            if (size !in 0..MAX_FRAME_BYTES) throw IOException("Frame too large: $size")
            if (size == 0) ByteArray(0) else receive(size)
        } ?: throw IOException("Read timed out")

    private suspend fun receive(count: Int): ByteArray =
        suspendCancellableCoroutine { cont ->
            nw_connection_receive(connection, count.convert(), count.convert()) { content, _, _, error ->
                // dispatch_data_t is an NSData on Apple platforms.
                val bytes = (content as? NSData)?.toByteArray()
                when {
                    error != null -> cont.failIfActive("Receive failed")
                    bytes?.size != count -> cont.failIfActive("Connection closed")
                    else -> cont.resumeIfActive(bytes)
                }
            }
        }

    override suspend fun writeFrame(bytes: ByteArray) {
        val wire = lengthDelimited(bytes)
        // A null destructor makes dispatch_data_create copy the buffer.
        val data = wire.usePinned { dispatch_data_create(it.addressOf(0), wire.size.convert(), null, null) }
        suspendCancellableCoroutine { cont ->
            // Not NW_CONNECTION_DEFAULT_MESSAGE_CONTEXT: reading that global into Kotlin raised an ObjC exception
            // in the block conversion and aborted the app on the first frame. On TCP a context of our own is the same.
            nw_connection_send(connection, data, nw_content_context_create("frame"), true) { error ->
                if (error != null) cont.failIfActive("Send failed") else cont.resumeIfActive(Unit)
            }
        }
    }

    override fun close() = nw_connection_cancel(connection)
}

/**
 * Network.framework for Connect on the local network. It is both halves because an `nw_listener`
 * advertises its own port: [advertise] publishes the listener that [listen] started.
 */
class NetworkLan :
    LanDiscovery,
    LanTransport {
    @Volatile private var listener: nw_listener_t = null

    @Volatile private var ownId: String? = null

    override suspend fun listen(onAccept: (ConnectLink) -> Unit): Int {
        val listener = nw_listener_create(tcpParameters()) ?: throw IOException("No listener")
        this.listener = listener
        nw_listener_set_queue(listener, queue)
        nw_listener_set_new_connection_handler(listener) { connection ->
            nw_connection_set_queue(connection, queue)
            nw_connection_start(connection)
            onAccept(NetworkLink(connection))
        }
        return suspendCancellableCoroutine { cont ->
            nw_listener_set_state_changed_handler(listener) { state, _ ->
                when (state) {
                    nw_listener_state_ready -> cont.resumeIfActive(nw_listener_get_port(listener).toInt())
                    nw_listener_state_failed, nw_listener_state_cancelled -> cont.failIfActive("Listener failed")
                }
            }
            cont.invokeOnCancellation { nw_listener_cancel(listener) }
            nw_listener_start(listener)
        }
    }

    override suspend fun dial(
        endpoint: LanEndpoint,
        timeoutMs: Long,
    ): ConnectLink {
        val connection = nw_connection_create((endpoint as NetworkEndpoint).endpoint, tcpParameters())
        nw_connection_set_queue(connection, queue)
        val connected =
            withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine { cont ->
                    nw_connection_set_state_changed_handler(connection) { state, _ ->
                        when (state) {
                            nw_connection_state_ready -> cont.resumeIfActive(true)
                            nw_connection_state_failed, nw_connection_state_cancelled -> cont.resumeIfActive(false)
                        }
                    }
                    // Also when the caller gives up, which the timeout below does not see.
                    cont.invokeOnCancellation { nw_connection_cancel(connection) }
                    nw_connection_start(connection)
                }
            }
        if (connected != true) {
            nw_connection_cancel(connection)
            throw IOException("Can't reach the device")
        }
        return NetworkLink(connection)
    }

    override fun close() {
        listener?.let { nw_listener_cancel(it) }
        listener = null
    }

    override fun advertise(
        deviceId: String,
        name: String,
        port: Int,
    ) {
        ownId = deviceId
        val txt = nw_txt_record_create_dictionary()
        val value = name.encodeToByteArray().asUByteArray()
        nw_txt_record_set_key(txt, "name", value.toCValues(), value.size.convert())
        val descriptor = nw_advertise_descriptor_create_bonjour_service(deviceId, CONNECT_SERVICE_TYPE, null)
        nw_advertise_descriptor_set_txt_record_object(descriptor, txt)
        listener?.let { nw_listener_set_advertise_descriptor(it, descriptor) }
    }

    override fun browse(): Flow<DiscoveryEvent> =
        callbackFlow {
            val descriptor = nw_browse_descriptor_create_bonjour_service(CONNECT_SERVICE_TYPE, null)
            nw_browse_descriptor_set_include_txt_record(descriptor, true)
            val browser = nw_browser_create(descriptor, null)
            nw_browser_set_queue(browser, queue)
            nw_browser_set_browse_results_changed_handler(browser) { old, new, _ ->
                val changes = nw_browse_result_get_changes(old, new)
                if (changes and nw_browse_result_change_result_removed.toULong() != 0uL) {
                    serviceName(old)?.let { trySend(DiscoveryEvent.Lost(it)) }
                }
                val found = nw_browse_result_change_result_added or nw_browse_result_change_txt_record_changed
                if (changes and found.toULong() != 0uL) {
                    val id = serviceName(new)
                    if (id != null && id != ownId) {
                        trySend(DiscoveryEvent.Found(id, txtName(new), NetworkEndpoint(nw_browse_result_copy_endpoint(new))))
                    }
                }
            }
            nw_browser_start(browser)
            awaitClose { nw_browser_cancel(browser) }
        }.buffer(Channel.UNLIMITED)

    override fun stop() {
        listener?.let { nw_listener_set_advertise_descriptor(it, null) }
    }

    private fun serviceName(result: NSObject?): String? =
        result?.let { nw_endpoint_get_bonjour_service_name(nw_browse_result_copy_endpoint(it))?.toKString() }

    private fun txtName(result: NSObject?): String {
        var name = ""
        nw_txt_record_access_key(nw_browse_result_copy_txt_record_object(result), "name") { _, found, value, length ->
            if (found == nw_txt_record_find_key_non_empty_value && value != null) {
                name = value.readBytes(length.toInt()).decodeToString()
            }
            true
        }
        return name
    }
}
