@file:OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)

package com.metrolist.music.ios

import com.metrolist.music.core.localizedString
import com.metrolist.music.playback.toMediaMetadata
import com.metrolist.music.playback.IosPlayer
import com.metrolist.music.listentogether.ConnectionState
import com.metrolist.music.listentogether.ListenTogetherEvent
import com.metrolist.music.listentogether.RoomRole
import com.metrolist.music.listentogether.TrackInfo
import com.metrolist.music.playback.IosPlayerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// The Listen Together room of the shared ListenTogetherManager, as the settings page shows it.

data class RoomUser(
    val id: String,
    val name: String,
    val isHost: Boolean,
    val isConnected: Boolean,
    val isSelf: Boolean,
)

/** A join request ([id] is the user's) or a song suggestion ([id] is the suggestion's) waiting for the host. */
data class RoomRequest(val id: String, val text: String)

data class ListenTogetherUiState(
    /** Null outside a room. */
    val roomCode: String?,
    val isHost: Boolean,
    /** What is being waited for, when something is. */
    val status: String?,
    val error: String?,
    val users: List<RoomUser>,
    val joinRequests: List<RoomRequest>,
    val suggestions: List<RoomRequest>,
    /** The player's own mute, which a guest's play button toggles instead of playing or pausing. */
    val isMuted: Boolean,
) {
    val isGuest: Boolean get() = roomCode != null && !isHost
}

private val manager get() = SharedDependencies.listenTogetherManager

/** The status line of a create or join that has not been answered yet. */
private val waiting = MutableStateFlow<String?>(null)

/** Why the last create or join did not end in a room. */
private val failure = MutableStateFlow<String?>(null)

// The answer to a create or join, and being removed from a room, only come as events.
private val answers: Job by lazy {
    CoroutineScope(SupervisorJob() + Dispatchers.Main).launch(start = CoroutineStart.UNDISPATCHED) {
        manager.events.collect { event ->
            when (event) {
                is ListenTogetherEvent.RoomCreated, is ListenTogetherEvent.JoinApproved, is ListenTogetherEvent.Reconnected -> {
                    waiting.value = null
                    failure.value = null
                }
                is ListenTogetherEvent.JoinRejected -> {
                    waiting.value = null
                    val denied = localizedString("join_request_denied")
                    failure.value =
                        when {
                            event.reason.isBlank() -> denied
                            event.reason.contains("invalid", ignoreCase = true) -> localizedString("invalid_room_code")
                            else -> "$denied: ${event.reason}"
                        }
                }
                is ListenTogetherEvent.ConnectionError -> {
                    waiting.value = null
                    failure.value = localizedString("listen_together_error")
                }
                // A request that was already sent is not sent again after the socket closes.
                is ListenTogetherEvent.Disconnected ->
                    if (waiting.value != null) {
                        waiting.value = null
                        failure.value = localizedString("listen_together_error")
                    }
                is ListenTogetherEvent.ServerError -> {
                    waiting.value = null
                    failure.value = event.message.ifBlank { localizedString("listen_together_error") }
                }
                is ListenTogetherEvent.Kicked -> failure.value = event.reason.ifBlank { null }
                else -> Unit
            }
        }
    }
}

// A guest hears the host's level as the player's own; it is not the guest's choice, so it goes back to full on leaving.
private val guestVolumeReset: Job by lazy {
    CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
        var previous = manager.role.value
        manager.role.collect { role ->
            if (previous == RoomRole.GUEST && role != RoomRole.GUEST) IosPlayerController.setVolume(1f)
            previous = role
        }
    }
}

private class RoomSession(
    val connection: ConnectionState,
    val users: List<RoomUser>,
    val roomCode: String?,
    val isHost: Boolean,
    val isMuted: Boolean,
)

fun listenTogetherState(): Flow<ListenTogetherUiState> {
    answers
    guestVolumeReset
    return combine(
        combine(manager.connectionState, manager.roomState, manager.role, manager.userId, IosPlayerController.isMuted) { connection, room, role, userId, muted ->
            RoomSession(
                connection,
                room?.users.orEmpty().map { RoomUser(it.user_id, it.username, it.is_host, it.is_connected, it.user_id == userId) },
                room?.room_code,
                role == RoomRole.HOST,
                muted,
            )
        },
        manager.pendingJoinRequests,
        manager.pendingSuggestions,
        waiting,
        failure,
    ) { session, joins, suggestions, waiting, failure ->
        val inRoom = session.roomCode != null
        ListenTogetherUiState(
            roomCode = session.roomCode,
            isHost = session.isHost,
            status =
                when {
                    session.connection == ConnectionState.RECONNECTING -> localizedString("listen_together_reconnecting")
                    inRoom -> null
                    waiting != null -> waiting
                    session.connection == ConnectionState.CONNECTING -> localizedString("listen_together_connecting")
                    else -> null
                },
            error =
                when {
                    session.connection == ConnectionState.ERROR -> localizedString("listen_together_error")
                    inRoom -> null
                    else -> failure
                },
            users = session.users,
            joinRequests = joins.map { RoomRequest(it.user_id, it.username) },
            suggestions =
                suggestions.map {
                    RoomRequest(
                        it.suggestion_id,
                        localizedString("listen_together_suggestion_received", it.from_username, it.track_info?.title.orEmpty()),
                    )
                },
            isMuted = session.isMuted,
        )
    }
}

/**
 * What a guest is told when the host changes the room's level and the guest syncs it. Read from the room
 * rather than the player, so the level taken on joining and a Connect controller's level are not reported
 * as the host's. Debounced: a host drag sends a step per hundredth, and every notice is also read out by VoiceOver.
 */
fun hostVolumeNotices(): Flow<String> =
    manager.role
        .flatMapLatest { role ->
            if (role == RoomRole.GUEST) {
                manager.roomState.mapNotNull { it?.volume }.distinctUntilChanged().drop(1)
            } else {
                emptyFlow()
            }
        }
        .filter { currentSettings().isOn(BoolSetting.LISTEN_TOGETHER_SYNC_VOLUME) }
        .debounce(400)
        .map { localizedString("listen_together_host_volume_notice", "${(it * 100).roundToInt()}%") }

private fun begin(status: String) {
    failure.value = null
    waiting.value = status
}

/** Connects first when needed; the room shows up in [listenTogetherState]. */
fun createRoom(username: String) {
    begin(localizedString("listen_together_connecting"))
    manager.createRoom(username)
}

/** The host has to let a guest in, so the answer can take a while. */
fun joinRoom(code: String, username: String) {
    begin(localizedString("joining_room", code))
    manager.joinRoom(code, username)
}

fun leaveRoom() {
    waiting.value = null
    failure.value = null
    manager.leaveRoom()
}

fun approveJoin(userId: String) = manager.approveJoin(userId)

fun rejectJoin(userId: String) = manager.rejectJoin(userId, "Rejected by host")

fun kick(userId: String) = manager.kickUser(userId, "Removed by host")

fun transferHost(userId: String) = manager.transferHost(userId)

/** For a guest: asks the host to queue the song. */
fun suggestTrack(item: Item) {
    val metadata = IosPlayer.videoOf(trackOf(item)).toMediaMetadata()
    manager.suggestTrack(
        TrackInfo(
            id = metadata.id,
            title = metadata.title,
            artist = metadata.artists.joinToString(", ") { it.name },
            album = metadata.album?.title,
            // The server wants a length; three minutes stands in for an unknown one, as on Android.
            duration = if (metadata.duration > 0) metadata.duration * 1000L else 180_000L,
            thumbnail = metadata.thumbnailUrl,
        ),
    )
}

fun approveSuggestion(id: String) = manager.approveSuggestion(id)

fun rejectSuggestion(id: String) = manager.rejectSuggestion(id, "Rejected by host")

/** iOS sets the system volume, not the player's level, so a host's guests follow this instead. */
fun reportHostVolume(volume: Float) = manager.reportHostVolume(volume)
