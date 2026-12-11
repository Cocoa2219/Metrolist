/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import android.content.Context
import android.os.SystemClock
import androidx.datastore.preferences.core.edit
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import com.metrolist.music.connect.proto.Command
import com.metrolist.music.connect.proto.Command.Action
import com.metrolist.music.connect.proto.DeviceState
import com.metrolist.music.connect.proto.GroupJoin
import com.metrolist.music.connect.proto.GroupLeave
import com.metrolist.music.connect.proto.GroupState
import com.metrolist.music.connect.proto.GroupSync
import com.metrolist.music.connect.proto.Message
import com.metrolist.music.connect.proto.Track
import com.metrolist.music.constants.ConnectSyncOffsetKey
import com.metrolist.music.extensions.getCurrentQueueIndex
import com.metrolist.music.extensions.getQueueWindows
import com.metrolist.music.extensions.metadata
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.playback.MusicService
import com.metrolist.music.playback.queues.ListQueue
import com.metrolist.music.utils.dataStore
import com.squareup.wire.ProtoReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okio.Buffer
import java.util.UUID
import kotlin.math.abs

/** A set of devices playing the same thing in sync. [memberIds] is in join order, leader first. */
data class ConnectGroup(
    val id: String,
    val leaderId: String,
    val memberIds: List<String>,
)

/**
 * Bridges [ConnectManager] and the local player: shares what this device plays, runs commands from
 * linked devices, moves playback between devices and keeps sync groups aligned. Everything that
 * touches the player runs on the main thread.
 */
class ConnectPlayback(
        private val context: Context,
        val manager: ConnectManager,
    ) : ConnectManager.Listener {
        private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var service: MusicService? = null

        private val _remoteStates = MutableStateFlow<Map<String, DeviceState>>(emptyMap())

        /** Latest state of every connected linked device. */
        val remoteStates: StateFlow<Map<String, DeviceState>> = _remoteStates.asStateFlow()

        private val _group = MutableStateFlow<ConnectGroup?>(null)
        val group: StateFlow<ConnectGroup?> = _group.asStateFlow()

        private var stateJob: Job? = null
        private var groupJob: Job? = null
        private var volumeJob: Job? = null
        private var suppressForwardUntil = 0L
        private var speedBeforeGroup: Float? = null
        private var syncOffsetMs = 0

        val ownId: String get() = manager.ownId

        private val isLeader: Boolean get() = _group.value?.leaderId == ownId

        init {
            manager.listener = this
            main.launch {
                context.dataStore.data
                    .map { it[ConnectSyncOffsetKey] ?: 0 }
                    .distinctUntilChanged()
                    .collect {
                        syncOffsetMs = it
                        scheduleStateBroadcast()
                    }
            }
        }

        fun attach(service: MusicService) {
            this.service = service
            manager.attach()
            volumeJob?.cancel()
            volumeJob = main.launch { service.playerVolume.collect { scheduleStateBroadcast() } }
        }

        fun detach() {
            leaveGroup()
            volumeJob?.cancel()
            service = null
            manager.detach()
        }

        // region Hooks from MusicService's player listener

        fun onPlayerEvents(events: Player.Events) {
            if (!events.containsAny(*STATE_EVENTS)) return
            scheduleStateBroadcast()
            if (isLeader) sendGroupSync()
            if (events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED)) {
                val playing = service?.player?.playWhenReady ?: return
                forwardToLeader(Command(action = if (playing) Action.PLAY else Action.PAUSE))
            }
        }

        fun onUserSeek() {
            val position = service?.player?.currentPosition ?: return
            forwardToLeader(Command(action = Action.SEEK, position_ms = position))
        }

        fun onMediaItemTransition(reason: Int) {
            if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_SEEK && reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) return
            val player = service?.player ?: return
            forwardToLeader(Command(action = Action.PLAY_QUEUE, tracks = playableQueue(), play = player.playWhenReady))
        }

        // endregion

        // region Controls used by the UI. [target] may be this device.

        fun command(
            target: String,
            command: Command,
        ) {
            if (target == ownId) main.launch { handleCommand(command) } else manager.send(target, Message(command = command))
        }

        fun play(target: String) = command(target, Command(action = Action.PLAY))

        fun pause(target: String) = command(target, Command(action = Action.PAUSE))

        fun next(target: String) = command(target, Command(action = Action.NEXT))

        fun previous(target: String) = command(target, Command(action = Action.PREVIOUS))

        fun seek(target: String, positionMs: Long) = command(target, Command(action = Action.SEEK, position_ms = positionMs))

        fun setVolume(target: String, volume: Float) = command(target, Command(action = Action.SET_VOLUME, volume = volume))

        fun skipTo(target: String, track: Track) = command(target, Command(action = Action.SKIP_TO, tracks = listOf(track)))

        fun setSyncOffset(target: String, offsetMs: Int) =
            command(target, Command(action = Action.SET_SYNC_OFFSET, offset_ms = offsetMs))

        /** Makes [device] play in sync with [target]'s group (or start one with [target]). */
        fun syncWith(device: String, target: String) =
            command(device, Command(action = Action.JOIN_GROUP, target_device = target))

        fun leaveGroup(device: String) = command(device, Command(action = Action.LEAVE_GROUP))

        /** Starts [to] on this device's queue and position; this device keeps playing. */
        fun copyTo(to: String) {
            val player = service?.player ?: return
            val queue = playableQueue()
            val position = if (queue.firstOrNull()?.id == player.currentMediaItem?.mediaId) player.currentPosition else 0L
            manager.send(to, Message(command = Command(action = Action.PLAY_QUEUE, tracks = queue, position_ms = position, play = true)))
        }

        fun moveTo(to: String) {
            copyTo(to)
            service?.player?.pause()
        }

        /** Takes over what [from] is playing and pauses it there. */
        fun moveHere(from: String) {
            val state = _remoteStates.value[from] ?: return
            val queue = state.queue.filter { it.isRemotePlayable() }
            if (queue.isEmpty()) return
            val position = if (queue.first().id == state.track?.id) interpolatedPosition(state) else 0L
            main.launch { playTracks(queue, position, play = true) }
            pause(from)
        }

        // endregion

        // region ConnectManager.Listener

        override fun onPeerConnected(peerId: String) {
            main.launch {
                buildState()?.let { manager.send(peerId, it) }
                if (isLeader && peerId in _group.value!!.memberIds) {
                    manager.send(peerId, groupStateMessage(_group.value!!))
                    sendGroupSync()
                }
            }
        }

        override fun onPeerDisconnected(peerId: String) {
            main.launch {
                _remoteStates.value -= peerId
                val group = _group.value ?: return@launch
                if (peerId !in group.memberIds) return@launch
                val rest = group.memberIds - peerId
                when {
                    rest.size < 2 -> clearGroup()
                    isLeader -> setGroup(group.copy(memberIds = rest)).also { broadcastGroupState() }
                    peerId == group.leaderId -> {
                        // Every member computes the same successor from the same join order.
                        setGroup(group.copy(leaderId = rest.first(), memberIds = rest))
                        if (isLeader) {
                            broadcastGroupState()
                            sendGroupSync()
                        }
                    }
                    else -> setGroup(group.copy(memberIds = rest))
                }
            }
        }

        override fun onMessage(
            peerId: String,
            message: Message,
        ) {
            main.launch {
                message.state?.let { _remoteStates.value += (peerId to it) }
                message.command?.let(::handleCommand)
                message.group_join?.let { onGroupJoin(peerId) }
                message.group_leave?.let { onGroupLeave(peerId) }
                message.group_state?.let(::onGroupState)
                message.group_sync?.let { applyGroupSync(peerId, it) }
            }
        }

        // endregion

        private fun handleCommand(command: Command) {
            if (command.hasUnknownAction()) return
            val group = _group.value
            if (group != null && !isLeader && command.action in GROUP_ACTIONS) {
                manager.send(group.leaderId, Message(command = command))
                return
            }
            val service = service ?: return
            val player = service.player
            when (command.action) {
                Action.PLAY -> player.play()
                Action.PAUSE -> player.pause()
                Action.SEEK -> player.seekTo(command.position_ms)
                Action.NEXT -> player.seekToNext()
                Action.PREVIOUS -> player.seekToPrevious()
                Action.SET_VOLUME -> service.playerVolume.value = command.volume.coerceIn(0f, 1f)
                Action.PLAY_QUEUE -> playTracks(command.tracks.filter { it.isRemotePlayable() }, command.position_ms, command.play)
                Action.ADD_TO_QUEUE -> {
                    val items = command.tracks.filter { it.isRemotePlayable() }.map { it.toMediaItem() }
                    if (command.play_next) service.playNext(items) else service.addToQueue(items)
                }
                Action.SKIP_TO -> {
                    val id = command.tracks.firstOrNull()?.id ?: return
                    val index = (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == id } ?: return
                    player.seekTo(index, 0L)
                }
                Action.JOIN_GROUP -> joinGroupWith(command.target_device)
                Action.LEAVE_GROUP -> leaveGroup()
                Action.SET_SYNC_OFFSET ->
                    main.launch {
                        context.dataStore.edit { it[ConnectSyncOffsetKey] = command.offset_ms.coerceIn(-MAX_OFFSET_MS, MAX_OFFSET_MS) }
                    }
                else -> Unit
            }
        }

        private fun playTracks(
            tracks: List<Track>,
            positionMs: Long,
            play: Boolean,
        ) {
            if (tracks.isEmpty()) return
            service?.playQueue(ListQueue(items = tracks.map { it.toMediaMetadata() }, position = positionMs), playWhenReady = play)
        }

        // region Sync groups

        private fun joinGroupWith(target: String) {
            if (target.isEmpty() || target == ownId) return
            val targetState = _remoteStates.value[target]
            val leader = targetState?.group_leader?.takeIf { it.isNotEmpty() } ?: target
            val current = _group.value
            if (current != null && current.id == targetState?.group_id) return
            if (current != null) {
                // Merging: a leader brings its whole group along.
                if (isLeader) current.memberIds.filter { it != ownId }.forEach { syncWith(it, leader) }
                else manager.send(current.leaderId, Message(group_leave = GroupLeave()))
                clearGroup()
            }
            manager.send(leader, Message(group_join = GroupJoin()))
        }

        private fun onGroupJoin(from: String) {
            val current = _group.value
            if (current != null && !isLeader) {
                // Already following someone else: point the newcomer at our leader.
                syncWith(from, current.leaderId)
                return
            }
            val group = current ?: ConnectGroup(UUID.randomUUID().toString(), ownId, listOf(ownId))
            setGroup(if (from in group.memberIds) group else group.copy(memberIds = group.memberIds + from))
            broadcastGroupState()
            sendGroupSync()
        }

        private fun onGroupLeave(from: String) {
            val group = _group.value?.takeIf { isLeader && from in it.memberIds } ?: return
            val rest = group.memberIds - from
            if (rest.size < 2) clearGroup() else setGroup(group.copy(memberIds = rest)).also { broadcastGroupState() }
        }

        private fun onGroupState(state: GroupState) {
            if (ownId !in state.member_ids || state.member_ids.size < 2) {
                if (_group.value?.id == state.group_id) clearGroup()
                return
            }
            setGroup(ConnectGroup(state.group_id, state.leader_id, state.member_ids))
            if (isLeader) {
                // Leadership was handed to us.
                broadcastGroupState()
                sendGroupSync()
            }
        }

        fun leaveGroup() {
            val group = _group.value ?: return
            if (isLeader) {
                val rest = group.memberIds - ownId
                val handover = groupStateMessage(ConnectGroup(group.id, rest.firstOrNull().orEmpty(), if (rest.size >= 2) rest else emptyList()))
                rest.forEach { manager.send(it, handover) }
            } else {
                manager.send(group.leaderId, Message(group_leave = GroupLeave()))
            }
            clearGroup()
        }

        private fun setGroup(group: ConnectGroup) {
            val player = service?.player
            if (_group.value == null && player != null) speedBeforeGroup = player.playbackParameters.speed
            _group.value = group
            scheduleStateBroadcast()
            if (groupJob?.isActive == true) return
            groupJob =
                main.launch {
                    while (isActive) {
                        val current = _group.value ?: break
                        // Leader: heartbeat so members can correct drift. Member: keep the clock estimate fresh.
                        if (isLeader) sendGroupSync() else manager.ping(current.leaderId)
                        delay(GROUP_TICK_MS)
                    }
                }
        }

        private fun clearGroup() {
            if (_group.value == null) return
            _group.value = null
            groupJob?.cancel()
            groupJob = null
            speedBeforeGroup?.let { setSpeed(it) }
            speedBeforeGroup = null
            scheduleStateBroadcast()
        }

        private fun broadcastGroupState() {
            val group = _group.value ?: return
            val message = groupStateMessage(group)
            group.memberIds.filter { it != ownId }.forEach { manager.send(it, message) }
        }

        private fun groupStateMessage(group: ConnectGroup) =
            Message(group_state = GroupState(group_id = group.id, leader_id = group.leaderId, member_ids = group.memberIds))

        private fun sendGroupSync() {
            val group = _group.value?.takeIf { isLeader } ?: return
            val player = service?.player ?: return
            val sync =
                Message(
                    group_sync =
                        GroupSync(
                            group_id = group.id,
                            queue = playableQueue(SYNC_QUEUE_SIZE),
                            playing = player.playWhenReady,
                            position_ms = player.currentPosition,
                            leader_time = SystemClock.elapsedRealtime(),
                            speed = player.playbackParameters.speed,
                        ),
                )
            group.memberIds.filter { it != ownId }.forEach { manager.send(it, sync) }
        }

        private fun applyGroupSync(
            from: String,
            sync: GroupSync,
        ) {
            val group = _group.value ?: return
            if (group.id != sync.group_id || group.leaderId != from) return
            val service = service ?: return
            val player = service.player
            val first = sync.queue.firstOrNull() ?: return
            val leaderNow = manager.peerClock(from)?.now()
            val elapsed = if (sync.playing && leaderNow != null) (leaderNow - sync.leader_time).coerceAtLeast(0L) else 0L
            // Positive offset plays ahead, to make up for output latency such as Bluetooth.
            val target = (sync.position_ms + (elapsed * sync.speed).toLong() + syncOffsetMs).coerceAtLeast(0L)
            suppressForwardUntil = SystemClock.elapsedRealtime() + SUPPRESS_FORWARD_MS

            if (player.currentMediaItem?.mediaId != first.id) {
                val index = (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == first.id }
                if (index != null) player.seekTo(index, target) else playTracks(sync.queue, target, sync.playing)
                setSpeed(sync.speed)
            } else if (sync.playing && player.playbackState == Player.STATE_READY && leaderNow != null) {
                val drift = target - player.currentPosition
                when {
                    abs(drift) > HARD_SYNC_MS -> {
                        player.seekTo(target)
                        setSpeed(sync.speed)
                    }
                    // Catch up or fall back over roughly one heartbeat, inaudibly.
                    abs(drift) > SOFT_SYNC_MS ->
                        setSpeed(sync.speed * (1f + (drift.toFloat() / GROUP_TICK_MS).coerceIn(-MAX_SPEED_NUDGE, MAX_SPEED_NUDGE)))
                    else -> setSpeed(sync.speed)
                }
            } else if (!sync.playing && abs(target - player.currentPosition) > HARD_SYNC_MS) {
                player.seekTo(target)
            }
            if (player.playWhenReady != sync.playing) player.playWhenReady = sync.playing
        }

        private fun setSpeed(speed: Float) {
            val player = service?.player ?: return
            if (player.playbackParameters.speed != speed) {
                player.playbackParameters = PlaybackParameters(speed, player.playbackParameters.pitch)
            }
        }

        private fun forwardToLeader(command: Command) {
            val group = _group.value ?: return
            if (isLeader || SystemClock.elapsedRealtime() < suppressForwardUntil) return
            manager.send(group.leaderId, Message(command = command))
        }

        // endregion

        // region State

        private fun scheduleStateBroadcast() {
            if (stateJob?.isActive == true) return
            stateJob =
                main.launch {
                    delay(STATE_DEBOUNCE_MS)
                    buildState()?.let(manager::broadcast)
                }
        }

        private fun buildState(): Message? {
            val service = service ?: return null
            val player = service.player
            val group = _group.value
            return Message(
                state =
                    DeviceState(
                        track = player.currentMediaItem?.metadata?.toTrack(),
                        playing = player.playWhenReady,
                        position_ms = player.currentPosition,
                        captured_at = System.currentTimeMillis(),
                        volume = service.playerVolume.value,
                        queue = queue(STATE_QUEUE_SIZE),
                        group_id = group?.id.orEmpty(),
                        group_leader = group?.leaderId.orEmpty(),
                        group_members = group?.memberIds.orEmpty(),
                        sync_offset_ms = syncOffsetMs,
                    ),
            )
        }

        private fun queue(limit: Int): List<Track> {
            val player = service?.player ?: return emptyList()
            val windows = player.getQueueWindows()
            val current = player.getCurrentQueueIndex().coerceAtLeast(0)
            return windows.drop(current).take(limit).mapNotNull { it.mediaItem.metadata?.toTrack() }
        }

        private fun playableQueue(limit: Int = MOVE_QUEUE_SIZE) = queue(limit).filter { it.isRemotePlayable() }

        // endregion

        companion object {
            private val STATE_EVENTS =
                intArrayOf(
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    Player.EVENT_PLAYBACK_STATE_CHANGED,
                    Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
                )
            private val GROUP_ACTIONS =
                setOf(
                    Action.PLAY, Action.PAUSE, Action.SEEK, Action.NEXT, Action.PREVIOUS,
                    Action.PLAY_QUEUE, Action.ADD_TO_QUEUE, Action.SKIP_TO,
                )
            private val YOUTUBE_ID = Regex("[A-Za-z0-9_-]{11}")

            private const val STATE_DEBOUNCE_MS = 250L
            private const val STATE_QUEUE_SIZE = 50
            private const val MOVE_QUEUE_SIZE = 100
            private const val SYNC_QUEUE_SIZE = 20
            private const val GROUP_TICK_MS = 2_000L
            private const val SOFT_SYNC_MS = 30L
            private const val HARD_SYNC_MS = 750L
            private const val MAX_SPEED_NUDGE = 0.05f
            private const val SUPPRESS_FORWARD_MS = 1_500L
            const val MAX_OFFSET_MS = 500

            /** Position of [state] now, assuming both devices' wall clocks roughly agree. */
            fun interpolatedPosition(state: DeviceState): Long {
                if (!state.playing) return state.position_ms
                val elapsed = (System.currentTimeMillis() - state.captured_at).coerceAtLeast(0L)
                val duration = state.track?.duration_ms?.takeIf { it > 0 } ?: Long.MAX_VALUE
                return (state.position_ms + elapsed).coerceAtMost(duration)
            }

            // Local files have no YouTube id, so other devices can't play them.
            private fun Track.isRemotePlayable() = YOUTUBE_ID.matches(id)

            // Wire decodes an action this build does not know as PLAY and keeps the raw value as an unknown field.
            private fun Command.hasUnknownAction(): Boolean {
                var unknown = false
                ProtoReader(Buffer().write(unknownFields)).run {
                    forEachTag { tag ->
                        if (tag == 1) unknown = true
                        readUnknownField(tag)
                    }
                }
                return unknown
            }

            private fun MediaMetadata.toTrack() =
                Track(
                    id = id,
                    title = title,
                    artist = artists.joinToString { it.name },
                    album = album?.title.orEmpty(),
                    duration_ms = duration * 1000L,
                    thumbnail = thumbnailUrl.orEmpty(),
                )

            private fun Track.toMediaItem() = toMediaMetadata().toMediaItem()

            private fun Track.toMediaMetadata() =
                MediaMetadata(
                    id = id,
                    title = title,
                    artists = listOf(MediaMetadata.Artist(id = null, name = artist)),
                    duration = (duration_ms / 1000).toInt(),
                    thumbnailUrl = thumbnail.takeIf(String::isNotEmpty),
                    album = album.takeIf(String::isNotEmpty)?.let { MediaMetadata.Album(id = "", title = it) },
                )
        }
    }
