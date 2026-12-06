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
import com.metrolist.music.connect.proto.ConnectProto.Command
import com.metrolist.music.connect.proto.ConnectProto.Command.Action
import com.metrolist.music.connect.proto.ConnectProto.DeviceState
import com.metrolist.music.connect.proto.ConnectProto.GroupJoin
import com.metrolist.music.connect.proto.ConnectProto.GroupLeave
import com.metrolist.music.connect.proto.ConnectProto.GroupState
import com.metrolist.music.connect.proto.ConnectProto.GroupSync
import com.metrolist.music.connect.proto.ConnectProto.Message
import com.metrolist.music.connect.proto.ConnectProto.Track
import com.metrolist.music.constants.ConnectSyncOffsetKey
import com.metrolist.music.extensions.getCurrentQueueIndex
import com.metrolist.music.extensions.getQueueWindows
import com.metrolist.music.extensions.metadata
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.MusicService
import com.metrolist.music.playback.queues.ListQueue
import com.metrolist.music.utils.dataStore
import dagger.hilt.android.qualifiers.ApplicationContext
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
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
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
@Singleton
class ConnectPlayback
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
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
                forwardToLeader(command(if (playing) Action.PLAY else Action.PAUSE))
            }
        }

        fun onUserSeek() {
            val position = service?.player?.currentPosition ?: return
            forwardToLeader(command(Action.SEEK).setPositionMs(position))
        }

        fun onMediaItemTransition(reason: Int) {
            if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_SEEK && reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) return
            val player = service?.player ?: return
            forwardToLeader(command(Action.PLAY_QUEUE).addAllTracks(playableQueue()).setPlay(player.playWhenReady))
        }

        // endregion

        // region Controls used by the UI. [target] may be this device.

        fun command(
            target: String,
            command: Command,
        ) {
            if (target == ownId) main.launch { handleCommand(command) } else manager.send(target, message(command))
        }

        fun play(target: String) = command(target, command(Action.PLAY).build())

        fun pause(target: String) = command(target, command(Action.PAUSE).build())

        fun next(target: String) = command(target, command(Action.NEXT).build())

        fun previous(target: String) = command(target, command(Action.PREVIOUS).build())

        fun seek(target: String, positionMs: Long) = command(target, command(Action.SEEK).setPositionMs(positionMs).build())

        fun setVolume(target: String, volume: Float) = command(target, command(Action.SET_VOLUME).setVolume(volume).build())

        fun skipTo(target: String, track: Track) = command(target, command(Action.SKIP_TO).addTracks(track).build())

        fun setSyncOffset(target: String, offsetMs: Int) =
            command(target, command(Action.SET_SYNC_OFFSET).setOffsetMs(offsetMs).build())

        /** Makes [device] play in sync with [target]'s group (or start one with [target]). */
        fun syncWith(device: String, target: String) =
            command(device, command(Action.JOIN_GROUP).setTargetDevice(target).build())

        fun leaveGroup(device: String) = command(device, command(Action.LEAVE_GROUP).build())

        /** Starts [to] on this device's queue and position; this device keeps playing. */
        fun copyTo(to: String) {
            val player = service?.player ?: return
            val queue = playableQueue()
            val position = if (queue.firstOrNull()?.id == player.currentMediaItem?.mediaId) player.currentPosition else 0L
            manager.send(to, message(command(Action.PLAY_QUEUE).addAllTracks(queue).setPositionMs(position).setPlay(true).build()))
        }

        fun moveTo(to: String) {
            copyTo(to)
            service?.player?.pause()
        }

        /** Takes over what [from] is playing and pauses it there. */
        fun moveHere(from: String) {
            val state = _remoteStates.value[from] ?: return
            val queue = state.queueList.filter { it.isRemotePlayable() }
            if (queue.isEmpty()) return
            val position = if (queue.first().id == state.track.id) interpolatedPosition(state) else 0L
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
                when {
                    message.hasState() -> _remoteStates.value += (peerId to message.state)
                    message.hasCommand() -> handleCommand(message.command)
                    message.hasGroupJoin() -> onGroupJoin(peerId)
                    message.hasGroupLeave() -> onGroupLeave(peerId)
                    message.hasGroupState() -> onGroupState(message.groupState)
                    message.hasGroupSync() -> applyGroupSync(peerId, message.groupSync)
                }
            }
        }

        // endregion

        private fun handleCommand(command: Command) {
            val group = _group.value
            if (group != null && !isLeader && command.action in GROUP_ACTIONS) {
                manager.send(group.leaderId, message(command))
                return
            }
            val service = service ?: return
            val player = service.player
            when (command.action) {
                Action.PLAY -> player.play()
                Action.PAUSE -> player.pause()
                Action.SEEK -> player.seekTo(command.positionMs)
                Action.NEXT -> player.seekToNext()
                Action.PREVIOUS -> player.seekToPrevious()
                Action.SET_VOLUME -> service.playerVolume.value = command.volume.coerceIn(0f, 1f)
                Action.PLAY_QUEUE -> playTracks(command.tracksList.filter { it.isRemotePlayable() }, command.positionMs, command.play)
                Action.ADD_TO_QUEUE -> {
                    val items = command.tracksList.filter { it.isRemotePlayable() }.map { it.toMediaItem() }
                    if (command.playNext) service.playNext(items) else service.addToQueue(items)
                }
                Action.SKIP_TO -> {
                    val id = command.tracksList.firstOrNull()?.id ?: return
                    val index = (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == id } ?: return
                    player.seekTo(index, 0L)
                }
                Action.JOIN_GROUP -> joinGroupWith(command.targetDevice)
                Action.LEAVE_GROUP -> leaveGroup()
                Action.SET_SYNC_OFFSET ->
                    main.launch {
                        context.dataStore.edit { it[ConnectSyncOffsetKey] = command.offsetMs.coerceIn(-MAX_OFFSET_MS, MAX_OFFSET_MS) }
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
            service?.playQueue(ListQueue(items = tracks.map { it.toMediaItem() }, position = positionMs), playWhenReady = play)
        }

        // region Sync groups

        private fun joinGroupWith(target: String) {
            if (target.isEmpty() || target == ownId) return
            val targetState = _remoteStates.value[target]
            val leader = targetState?.groupLeader?.takeIf { it.isNotEmpty() } ?: target
            val current = _group.value
            if (current != null && current.id == targetState?.groupId) return
            if (current != null) {
                // Merging: a leader brings its whole group along.
                if (isLeader) current.memberIds.filter { it != ownId }.forEach { syncWith(it, leader) }
                else manager.send(current.leaderId, message { setGroupLeave(GroupLeave.getDefaultInstance()) })
                clearGroup()
            }
            manager.send(leader, message { setGroupJoin(GroupJoin.getDefaultInstance()) })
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
            if (ownId !in state.memberIdsList || state.memberIdsCount < 2) {
                if (_group.value?.id == state.groupId) clearGroup()
                return
            }
            setGroup(ConnectGroup(state.groupId, state.leaderId, state.memberIdsList))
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
                manager.send(group.leaderId, message { setGroupLeave(GroupLeave.getDefaultInstance()) })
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
            message {
                setGroupState(
                    GroupState.newBuilder().setGroupId(group.id).setLeaderId(group.leaderId).addAllMemberIds(group.memberIds),
                )
            }

        private fun sendGroupSync() {
            val group = _group.value?.takeIf { isLeader } ?: return
            val player = service?.player ?: return
            val sync =
                message {
                    setGroupSync(
                        GroupSync.newBuilder()
                            .setGroupId(group.id)
                            .addAllQueue(playableQueue(SYNC_QUEUE_SIZE))
                            .setPlaying(player.playWhenReady)
                            .setPositionMs(player.currentPosition)
                            .setLeaderTime(SystemClock.elapsedRealtime())
                            .setSpeed(player.playbackParameters.speed),
                    )
                }
            group.memberIds.filter { it != ownId }.forEach { manager.send(it, sync) }
        }

        private fun applyGroupSync(
            from: String,
            sync: GroupSync,
        ) {
            val group = _group.value ?: return
            if (group.id != sync.groupId || group.leaderId != from) return
            val service = service ?: return
            val player = service.player
            val first = sync.queueList.firstOrNull() ?: return
            val leaderNow = manager.peerClock(from)?.now()
            val elapsed = if (sync.playing && leaderNow != null) (leaderNow - sync.leaderTime).coerceAtLeast(0L) else 0L
            // Positive offset plays ahead, to make up for output latency such as Bluetooth.
            val target = (sync.positionMs + (elapsed * sync.speed).toLong() + syncOffsetMs).coerceAtLeast(0L)
            suppressForwardUntil = SystemClock.elapsedRealtime() + SUPPRESS_FORWARD_MS

            if (player.currentMediaItem?.mediaId != first.id) {
                val index = (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == first.id }
                if (index != null) player.seekTo(index, target) else playTracks(sync.queueList, target, sync.playing)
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

        private fun forwardToLeader(command: Command.Builder) {
            val group = _group.value ?: return
            if (isLeader || SystemClock.elapsedRealtime() < suppressForwardUntil) return
            manager.send(group.leaderId, message(command.build()))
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
            val state =
                DeviceState.newBuilder()
                    .setPlaying(player.playWhenReady)
                    .setPositionMs(player.currentPosition)
                    .setCapturedAt(System.currentTimeMillis())
                    .setVolume(service.playerVolume.value)
                    .addAllQueue(queue(STATE_QUEUE_SIZE))
                    .setSyncOffsetMs(syncOffsetMs)
            player.currentMediaItem?.metadata?.let { state.setTrack(it.toTrack()) }
            _group.value?.let { state.setGroupId(it.id).setGroupLeader(it.leaderId).addAllGroupMembers(it.memberIds) }
            return message { setState(state) }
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
                if (!state.playing) return state.positionMs
                val elapsed = (System.currentTimeMillis() - state.capturedAt).coerceAtLeast(0L)
                val duration = state.track.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE
                return (state.positionMs + elapsed).coerceAtMost(duration)
            }

            // Local files have no YouTube id, so other devices can't play them.
            private fun Track.isRemotePlayable() = YOUTUBE_ID.matches(id)

            private fun command(action: Action) = Command.newBuilder().setAction(action)

            private fun message(command: Command) = Message.newBuilder().setCommand(command).build()

            private inline fun message(block: Message.Builder.() -> Unit) = Message.newBuilder().apply(block).build()

            private fun MediaMetadata.toTrack() =
                Track.newBuilder()
                    .setId(id)
                    .setTitle(title)
                    .setArtist(artists.joinToString { it.name })
                    .setAlbum(album?.title.orEmpty())
                    .setDurationMs(duration * 1000L)
                    .setThumbnail(thumbnailUrl.orEmpty())
                    .build()

            private fun Track.toMediaItem() =
                MediaMetadata(
                    id = id,
                    title = title,
                    artists = listOf(MediaMetadata.Artist(id = null, name = artist)),
                    duration = (durationMs / 1000).toInt(),
                    thumbnailUrl = thumbnail.takeIf(String::isNotEmpty),
                    album = album.takeIf(String::isNotEmpty)?.let { MediaMetadata.Album(id = "", title = it) },
                ).toMediaItem()
        }
    }
