package com.metrolist.music.ios

import com.metrolist.music.connect.ConnectPlayback
import com.metrolist.music.constants.ConnectSyncOffsetKey
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.localizedString
import com.metrolist.music.utils.dataStore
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
    /** The device this one plays on: Now Playing shows and controls it. */
    val isTarget: Boolean,
    /** What it plays, for its row; null when it plays nothing. */
    val trackTitle: String?,
    val trackArtist: String?,
    /** In a synced group, and with whom: then its row offers leaving it and the sync offset. */
    val groupId: String?,
    val syncOffsetMs: Int,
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
    /** The synced group this device is in, if any. */
    val ownGroupId: String?,
    val ownSyncOffsetMs: Int,
)

private val playback get() = SharedDependencies.connectPlayback
private val manager get() = SharedDependencies.connectManager

fun outputState(): Flow<OutputState> =
    combine(
        combine(manager.devices, playback.remoteStates, manager.linkPrompt) { devices, states, prompt -> Triple(devices, states, prompt) },
        playback.target,
        playback.group,
        ownSyncOffset(),
    ) { (devices, states, prompt), target, group, ownOffset ->
        OutputState(
            devices.map {
                val state = states[it.id]
                ConnectDeviceRow(
                    id = it.id,
                    name = it.name,
                    linked = it.linked,
                    online = it.online,
                    needsRelink = it.needsRelink,
                    isPlaying = state?.playing == true,
                    volume = state?.volume ?: 1f,
                    isTarget = it.id == target,
                    trackTitle = state?.track?.title,
                    trackArtist = state?.track?.artist,
                    groupId = state?.group_id?.takeIf(String::isNotEmpty),
                    syncOffsetMs = state?.sync_offset_ms ?: 0,
                )
            },
            prompt?.let {
                ConnectLinkPrompt(
                    localizedString(if (it.incoming) "connect_link_request_title" else "connect_linking_title", it.deviceName),
                    it.code.chunked(3).joinToString(" ") + "\n" +
                        localizedString(if (it.incoming) "connect_link_request_message" else "connect_linking_message", it.deviceName),
                    it.incoming,
                )
            },
            group?.id,
            ownOffset,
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

/** Plays on [deviceId] from now on, taking along what plays now, as picking a device in Spotify does. */
fun selectDevice(deviceId: String) = playback.select(deviceId)

/** Plays on this device again, taking along what the device played on plays. */
fun selectThisDevice() = playback.select(playback.ownId)

/** Shows and controls [deviceId] in Now Playing without moving what plays anywhere. */
fun controlDevice(deviceId: String) = playback.control(deviceId)

/** Shows and controls this device again; whatever plays on the other device keeps playing. */
fun controlThisDevice() = playback.controlLocally()

/** Starts this device's queue on [deviceId] and keeps playing here. */
fun sendPlaybackTo(deviceId: String) = playback.copyTo(deviceId)

fun togglePlayPauseOn(deviceId: String) =
    if (playback.remoteStates.value[deviceId]?.playing == true) playback.pause(deviceId) else playback.play(deviceId)

fun nextOn(deviceId: String) = playback.next(deviceId)

/** Plays this device in sync with [deviceId], or with the group it is in. */
fun syncWith(deviceId: String) = playback.syncWith(playback.ownId, deviceId)

fun leaveGroup() = playback.leaveGroup()

/** Takes [deviceId] out of the group it is in. */
fun removeFromGroup(deviceId: String) = playback.leaveGroup(deviceId)

/** Sets how far [deviceId] (this device when null) plays ahead in a synced group, to make up for output latency. */
fun setSyncOffset(deviceId: String?, offsetMs: Int) = playback.setSyncOffset(deviceId ?: playback.ownId, offsetMs)

/** This device's own sync offset. */
fun ownSyncOffset(): Flow<Int> = PlatformContext.INSTANCE.dataStore.data.map { it[ConnectSyncOffsetKey] ?: 0 }

const val MAX_SYNC_OFFSET_MS = ConnectPlayback.MAX_OFFSET_MS

/** "Playing on …", in place of the artist while the app plays on another device. */
fun playingOnText(deviceName: String) = localizedString("connect_playing_on", deviceName)

fun controllingText(deviceName: String) = localizedString("connect_controlling", deviceName)

fun setRemoteVolume(deviceId: String, volume: Float) = playback.setVolume(deviceId, volume)
