package com.metrolist.music.ios

import com.metrolist.music.core.localizedString
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

// Where the music plays: the other Metrolist devices of ConnectManager.

data class ConnectDeviceRow(
    val id: String,
    val name: String,
    val linked: Boolean,
    /** Linked and reachable right now, so playback can be moved to it. */
    val online: Boolean,
    val needsRelink: Boolean,
    val isPlaying: Boolean,
    /** The device's own player level, 0 to 1. */
    val volume: Float,
)

/** A link in progress: both devices show the same code, and the one that was asked approves. */
data class ConnectLinkPrompt(
    val title: String,
    val message: String,
    /** This device was asked, so it has the button that links. */
    val incoming: Boolean,
)

data class OutputState(
    val devices: List<ConnectDeviceRow>,
    val linkPrompt: ConnectLinkPrompt?,
)

private val playback get() = SharedDependencies.connectPlayback
private val manager get() = SharedDependencies.connectManager

fun outputState(): Flow<OutputState> =
    combine(manager.devices, playback.remoteStates, manager.linkPrompt) { devices, states, prompt ->
        OutputState(
            devices.map {
                val state = states[it.id]
                ConnectDeviceRow(it.id, it.name, it.linked, it.online, it.needsRelink, state?.playing == true, state?.volume ?: 1f)
            },
            prompt?.let {
                ConnectLinkPrompt(
                    localizedString(if (it.incoming) "connect_link_request_title" else "connect_linking_title", it.deviceName),
                    it.code.chunked(3).joinToString(" ") + "\n" +
                        localizedString(if (it.incoming) "connect_link_request_message" else "connect_linking_message", it.deviceName),
                    it.incoming,
                )
            },
        )
    }

/** One text for each link this device asked for that did not happen. */
fun linkFailures(): Flow<String> =
    manager.linkFailures.map {
        localizedString(if (it.reachable) "connect_link_declined" else "connect_link_unreachable", it.deviceName)
    }

fun requestLink(deviceId: String) = manager.requestLink(deviceId)

fun confirmLink() = manager.confirmLink()

fun cancelLink() = manager.cancelLink()

fun unlinkDevice(deviceId: String) = manager.unlink(deviceId)

/** Starts this device's queue on [deviceId] at the current position and pauses here. */
fun movePlaybackTo(deviceId: String) = playback.moveTo(deviceId)

/** Takes over what [deviceId] plays and pauses it there. */
fun movePlaybackHere(deviceId: String) = playback.moveHere(deviceId)

fun setRemoteVolume(deviceId: String, volume: Float) = playback.setVolume(deviceId, volume)
