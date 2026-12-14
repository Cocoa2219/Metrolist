/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import androidx.datastore.preferences.core.edit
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
import com.metrolist.music.constants.ConnectTargetKey
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.currentTimeMillis
import com.metrolist.music.core.elapsedRealtimeMillis
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.PlayerController
import com.metrolist.music.playback.PlayerEvent
import com.metrolist.music.playback.TransitionReason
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okio.Buffer
import kotlin.math.abs
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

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
        private val context: PlatformContext,
        val manager: ConnectManager,
    ) : ConnectManager.Listener {
        private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var player: ConnectPlayer? = null

        private val _remoteStates = MutableStateFlow<Map<String, DeviceState>>(emptyMap())

        /** Latest state of every connected linked device. */
        val remoteStates: StateFlow<Map<String, DeviceState>> = _remoteStates.asStateFlow()

        private val _group = MutableStateFlow<ConnectGroup?>(null)
        val group: StateFlow<ConnectGroup?> = _group.asStateFlow()

        private val _target = MutableStateFlow<String?>(null)

        /** The linked device this device's player shows and controls, or null for this device. */
        val target: StateFlow<String?> = _target.asStateFlow()

        // The device last picked, kept across launches, and whether this device was picked since launch.
        private var lastTarget: String? = null
        private var localPicked = false

        private var stateJob: Job? = null
        private var groupJob: Job? = null
        private var volumeJob: Job? = null
        private var eventsJob: Job? = null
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
            main.launch {
                lastTarget = context.dataStore.data.first()[ConnectTargetKey]
                reconcileTarget()
            }
        }

        /** The owner of [player] then calls the hooks below from its player listener. */
        fun attach(player: ConnectPlayer) {
            this.player = player
            manager.attach()
            volumeJob?.cancel()
            volumeJob = main.launch { player.volume.collect { scheduleStateBroadcast() } }
        }

        /** Attaches to [controller] and takes the hooks from its events. */
        fun attach(controller: PlayerController) {
            attach(ControllerConnectPlayer(controller))
            eventsJob?.cancel()
            eventsJob =
                main.launch {
                    controller.events.collect { event ->
                        onPlayerStateChanged(playWhenReadyChanged = event is PlayerEvent.PlayWhenReadyChanged)
                        when (event) {
                            is PlayerEvent.Seek -> onUserSeek()
                            is PlayerEvent.MediaItemTransition ->
                                if (event.reason == TransitionReason.SEEK || event.reason == TransitionReason.PLAYLIST_CHANGED) {
                                    onQueueChangedByUser()
                                }
                            else -> Unit
                        }
                    }
                }
        }

        fun detach() {
            leaveGroup()
            volumeJob?.cancel()
            eventsJob?.cancel()
            player = null
            manager.detach()
        }

        // region Hooks from the player's listener

        /** The item, play/pause, readiness, position, queue or speed changed. */
        fun onPlayerStateChanged(playWhenReadyChanged: Boolean) {
            scheduleStateBroadcast()
            if (isLeader) sendGroupSync()
            if (playWhenReadyChanged) {
                val playing = player?.playWhenReady ?: return
                // Something started playback here, such as a device moving it here: show this device again.
                if (playing && _target.value != null) pick(null)
                forwardToLeader(Command(action = if (playing) Action.PLAY else Action.PAUSE))
            }
        }

        fun onUserSeek() {
            val position = player?.positionMs ?: return
            forwardToLeader(Command(action = Action.SEEK, position_ms = position))
        }

        /** The user skipped to another item or replaced the queue. */
        fun onQueueChangedByUser() {
            val player = player ?: return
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
            val player = player ?: return
            val queue = playableQueue()
            val position = if (queue.firstOrNull()?.id == player.currentMediaId) player.positionMs else 0L
            manager.send(to, Message(command = Command(action = Action.PLAY_QUEUE, tracks = queue, position_ms = position, play = true)))
        }

        fun moveTo(to: String) {
            copyTo(to)
            player?.playWhenReady = false
            pick(to)
        }

        /** Takes over what [from] is playing and pauses it there. */
        fun moveHere(from: String) {
            val (queue, position) = remoteQueue(from) ?: return
            main.launch { playTracks(queue, position, play = true) }
            pause(from)
            pick(null)
        }

        fun playQueue(
            target: String,
            tracks: List<Track>,
            positionMs: Long,
        ) = command(target, Command(action = Action.PLAY_QUEUE, tracks = tracks.filter { it.isRemotePlayable() }, position_ms = positionMs, play = true))

        fun addToQueue(
            target: String,
            tracks: List<Track>,
            playNext: Boolean,
        ) = command(target, Command(action = Action.ADD_TO_QUEUE, tracks = tracks.filter { it.isRemotePlayable() }, play_next = playNext))

        /**
         * Makes [device] the one this device's player shows and controls, moving what plays now along with
         * it, as Spotify does when another device is picked.
         */
        fun select(device: String) {
            val current = _target.value
            if (device == current || (device == ownId && current == null)) return
            when {
                device == ownId -> if (_remoteStates.value[current]?.playing == true) moveHere(current!!) else pick(null)
                current != null && _remoteStates.value[current]?.playing == true -> {
                    val (queue, position) = remoteQueue(current) ?: return pick(device)
                    playQueue(device, queue, position)
                    pause(current)
                    pick(device)
                }
                player?.playWhenReady == true -> moveTo(device)
                else -> pick(device)
            }
        }

        /** Shows and controls this device again and leaves [target] as it is. */
        fun controlLocally() = pick(null)

        private fun pick(device: String?) {
            _target.value = device
            lastTarget = device
            localPicked = device == null
            main.launch {
                context.dataStore.edit { if (device == null) it -= ConnectTargetKey else it[ConnectTargetKey] = device }
            }
        }

        /**
         * Follows the target as devices come and go: the device picked last, once it is back online, or
         * else the only device playing while nothing plays here. With more than one playing nothing is
         * picked, and the UI asks.
         */
        private fun reconcileTarget() {
            val states = _remoteStates.value
            val current = _target.value
            if (current != null) {
                if (current !in states) _target.value = null
                return
            }
            if (player?.playWhenReady == true) return
            _target.value =
                lastTarget?.takeIf { it in states }
                    ?: states.filterValues { it.playing }.keys.singleOrNull()?.takeIf { !localPicked }
        }

        private fun remoteQueue(from: String): Pair<List<Track>, Long>? {
            val state = _remoteStates.value[from] ?: return null
            val queue = state.queue.filter { it.isRemotePlayable() }
            if (queue.isEmpty()) return null
            return queue to if (queue.first().id == state.track?.id) interpolatedPosition(state) else 0L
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
                reconcileTarget()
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
                message.state?.let {
                    _remoteStates.value += (peerId to it)
                    reconcileTarget()
                }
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
            val player = player ?: return
            when (command.action) {
                Action.PLAY -> player.playWhenReady = true
                Action.PAUSE -> player.playWhenReady = false
                Action.SEEK -> player.seekTo(command.position_ms)
                Action.NEXT -> player.seekToNext()
                Action.PREVIOUS -> player.seekToPrevious()
                Action.SET_VOLUME -> player.setVolume(command.volume.coerceIn(0f, 1f))
                Action.PLAY_QUEUE -> playTracks(command.tracks.filter { it.isRemotePlayable() }, command.position_ms, command.play)
                Action.ADD_TO_QUEUE -> {
                    val items = command.tracks.filter { it.isRemotePlayable() }.map { it.toMediaMetadata() }
                    if (command.play_next) player.playNext(items) else player.addToQueue(items)
                }
                Action.SKIP_TO -> {
                    val id = command.tracks.firstOrNull()?.id ?: return
                    player.seekToItem(id, 0L)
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
            player?.playQueue(tracks.map { it.toMediaMetadata() }, positionMs, play)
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

        @OptIn(ExperimentalUuidApi::class)
        private fun onGroupJoin(from: String) {
            val current = _group.value
            if (current != null && !isLeader) {
                // Already following someone else: point the newcomer at our leader.
                syncWith(from, current.leaderId)
                return
            }
            val group = current ?: ConnectGroup(Uuid.random().toString(), ownId, listOf(ownId))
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
            val player = player
            if (_group.value == null && player != null) speedBeforeGroup = player.speed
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
            val player = player ?: return
            val sync =
                Message(
                    group_sync =
                        GroupSync(
                            group_id = group.id,
                            queue = playableQueue(SYNC_QUEUE_SIZE),
                            playing = player.playWhenReady,
                            position_ms = player.positionMs,
                            leader_time = elapsedRealtimeMillis(),
                            speed = player.speed,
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
            val player = player ?: return
            val first = sync.queue.firstOrNull() ?: return
            val leaderNow = manager.peerClock(from)?.now()
            val elapsed = if (sync.playing && leaderNow != null) (leaderNow - sync.leader_time).coerceAtLeast(0L) else 0L
            // Positive offset plays ahead, to make up for output latency such as Bluetooth.
            val target = (sync.position_ms + (elapsed * sync.speed).toLong() + syncOffsetMs).coerceAtLeast(0L)
            suppressForwardUntil = elapsedRealtimeMillis() + SUPPRESS_FORWARD_MS

            if (player.currentMediaId != first.id) {
                if (!player.seekToItem(first.id, target)) playTracks(sync.queue, target, sync.playing)
                setSpeed(sync.speed)
            } else if (sync.playing && player.isReady && leaderNow != null) {
                val drift = target - player.positionMs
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
            } else if (!sync.playing && abs(target - player.positionMs) > HARD_SYNC_MS) {
                player.seekTo(target)
            }
            if (player.playWhenReady != sync.playing) player.playWhenReady = sync.playing
        }

        private fun setSpeed(speed: Float) {
            val player = player ?: return
            if (player.speed != speed) player.setSpeed(speed)
        }

        private fun forwardToLeader(command: Command) {
            val group = _group.value ?: return
            if (isLeader || elapsedRealtimeMillis() < suppressForwardUntil) return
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
            val player = player ?: return null
            val group = _group.value
            return Message(
                state =
                    DeviceState(
                        track = player.currentMetadata?.toTrack(),
                        playing = player.playWhenReady,
                        position_ms = player.positionMs,
                        captured_at = currentTimeMillis(),
                        volume = player.volume.value,
                        queue = queue(STATE_QUEUE_SIZE),
                        group_id = group?.id.orEmpty(),
                        group_leader = group?.leaderId.orEmpty(),
                        group_members = group?.memberIds.orEmpty(),
                        sync_offset_ms = syncOffsetMs,
                    ),
            )
        }

        private fun queue(limit: Int): List<Track> = player?.queue(limit).orEmpty().map { it.toTrack() }

        private fun playableQueue(limit: Int = MOVE_QUEUE_SIZE) = queue(limit).filter { it.isRemotePlayable() }

        // endregion

        companion object {
            private val GROUP_ACTIONS =
                setOf(
                    Action.PLAY, Action.PAUSE, Action.SEEK, Action.NEXT, Action.PREVIOUS,
                    Action.PLAY_QUEUE, Action.ADD_TO_QUEUE, Action.SKIP_TO,
                )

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
                val elapsed = (currentTimeMillis() - state.captured_at).coerceAtLeast(0L)
                val duration = state.track?.duration_ms?.takeIf { it > 0 } ?: Long.MAX_VALUE
                return (state.position_ms + elapsed).coerceAtMost(duration)
            }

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
        }
    }

private val YOUTUBE_ID = Regex("[A-Za-z0-9_-]{11}")

// Local files have no YouTube id, so other devices can't play them.
fun Track.isRemotePlayable() = YOUTUBE_ID.matches(id)

fun MediaMetadata.toTrack() =
    Track(
        id = id,
        title = title,
        artist = artists.joinToString { it.name },
        album = album?.title.orEmpty(),
        duration_ms = duration * 1000L,
        thumbnail = thumbnailUrl.orEmpty(),
    )

fun Track.toMediaMetadata() =
    MediaMetadata(
        id = id,
        title = title,
        artists = listOf(MediaMetadata.Artist(id = null, name = artist)),
        duration = (duration_ms / 1000).toInt(),
        thumbnailUrl = thumbnail.takeIf(String::isNotEmpty),
        album = album.takeIf(String::isNotEmpty)?.let { MediaMetadata.Album(id = "", title = it) },
    )
