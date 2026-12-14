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
import com.metrolist.music.connect.proto.Repeat
import com.metrolist.music.connect.proto.Track
import com.metrolist.music.constants.ConnectSyncOffsetKey
import com.metrolist.music.constants.ConnectTargetKey
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.currentTimeMillis
import com.metrolist.music.core.elapsedRealtimeMillis
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.PlayerController
import com.metrolist.music.playback.PlayerEvent
import com.metrolist.music.playback.RepeatMode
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

/** A set of devices playing the same thing in sync. Every member is equal: there is no leader. */
data class ConnectGroup(
    val id: String,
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

        /**
         * The group's playback as this device last heard it: [positionMs] held at this device's
         * elapsedRealtime [localAnchor]. The newest ([version], [author]) wins, whoever sent it.
         */
        private class Timeline(
            val queue: List<Track>,
            val playing: Boolean,
            val positionMs: Long,
            val speed: Float,
            val shuffle: Boolean,
            val repeat: RepeatMode,
            val queueTitle: String?,
            val version: Long,
            val author: String,
            /** Who sent it, and when [positionMs] held by that device's clock, so the anchor can follow later clock estimates. */
            val sender: String,
            val senderTime: Long,
            var localAnchor: Long,
        ) {
            fun positionAt(now: Long): Long = if (playing) positionMs + ((now - localAnchor) * speed).toLong() else positionMs

            fun isNewerThan(other: Timeline?): Boolean =
                other == null || version > other.version || (version == other.version && author > other.author)
        }

        private var timeline: Timeline? = null

        /** Lamport clock of the group's changes, so that the latest one wins on every member. */
        private var lamport = 0L
        private var publishJob: Job? = null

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
                    // Shuffle and repeat are no events of the controller's.
                    launch { controller.shuffleModeEnabled.collect { onPlayerStateChanged(playWhenReadyChanged = false) } }
                    launch { controller.repeat.collect { onPlayerStateChanged(playWhenReadyChanged = false) } }
                    controller.events.collect { event ->
                        // As on Android, where the transition comes before the state: a user's skip is seen as one.
                        when (event) {
                            is PlayerEvent.Seek -> onUserSeek()
                            is PlayerEvent.MediaItemTransition ->
                                if (event.reason == TransitionReason.SEEK || event.reason == TransitionReason.PLAYLIST_CHANGED) {
                                    onQueueChangedByUser()
                                }
                            else -> Unit
                        }
                        onPlayerStateChanged(playWhenReadyChanged = event is PlayerEvent.PlayWhenReadyChanged)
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
            val player = player ?: return
            // Something started playback here, such as a device moving it here: show this device again.
            if (playWhenReadyChanged && player.playWhenReady && _target.value != null) pick(null)
            val timeline = timeline ?: return
            val now = elapsedRealtimeMillis()
            if (publishJob?.isActive == true || now < suppressForwardUntil) return
            val current = player.currentMediaId
            if (current != timeline.queue.firstOrNull()?.id && timeline.author != ownId) {
                // Moved on by itself: the track that made the group's latest change goes on to its own next one, which
                // with shuffle differs from this device's, so this device takes that one and leaves the change to it.
                val next = timeline.queue.getOrNull(1)
                if (next != null) {
                    this.timeline =
                        Timeline(
                            queue = timeline.queue.drop(1),
                            playing = timeline.playing,
                            positionMs = 0L,
                            speed = timeline.speed,
                            shuffle = timeline.shuffle,
                            repeat = timeline.repeat,
                            queueTitle = timeline.queueTitle,
                            version = timeline.version,
                            author = timeline.author,
                            sender = ownId,
                            senderTime = now,
                            localAnchor = now,
                        )
                    if (current != next.id) followTimeline()
                    return
                }
            }
            // A pause, a skip, the next track, a mode or (on the device that made the last change) a jump such as a
            // repeat-one restart is the group's new playback.
            val drifted =
                timeline.author == ownId && current == timeline.queue.firstOrNull()?.id &&
                    abs(player.positionMs - syncOffsetMs - timeline.positionAt(now)) > HARD_SYNC_MS
            if (player.playWhenReady != timeline.playing ||
                current != timeline.queue.firstOrNull()?.id ||
                player.shuffle != timeline.shuffle ||
                player.repeat != timeline.repeat ||
                drifted
            ) {
                publishTimeline()
            }
        }

        fun onUserSeek() = publishTimeline()

        /** The user skipped to another item or replaced the queue. */
        fun onQueueChangedByUser() = publishTimeline()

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

        fun setShuffle(target: String, shuffle: Boolean) = command(target, Command(action = Action.SET_SHUFFLE, shuffle = shuffle))

        fun setRepeat(target: String, repeat: RepeatMode) = command(target, Command(action = Action.SET_REPEAT, repeat = repeat.toProto()))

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
            manager.send(
                to,
                Message(
                    command =
                        Command(
                            action = Action.PLAY_QUEUE,
                            tracks = queue,
                            position_ms = position,
                            play = true,
                            queue_title = player.queueTitle.orEmpty(),
                        ),
                ),
            )
            setShuffle(to, player.shuffle)
            setRepeat(to, player.repeat)
        }

        fun moveTo(to: String) {
            copyTo(to)
            player?.playWhenReady = false
            pick(to)
        }

        /** Takes over what [from] is playing and pauses it there. */
        fun moveHere(from: String) {
            val (queue, position) = remoteQueue(from) ?: return
            val state = _remoteStates.value[from]
            main.launch {
                playTracks(queue, position, play = true, title = state?.queue_title)
                state?.let {
                    player?.shuffle = it.shuffle
                    player?.repeat = it.repeat.toMode()
                }
            }
            pause(from)
            pick(null)
        }

        fun playQueue(
            target: String,
            tracks: List<Track>,
            positionMs: Long,
            title: String? = null,
        ) = command(
            target,
            Command(
                action = Action.PLAY_QUEUE,
                tracks = tracks.filter { it.isRemotePlayable() },
                position_ms = positionMs,
                play = true,
                queue_title = title.orEmpty(),
            ),
        )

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
                    playQueue(device, queue, position, _remoteStates.value[current]?.queue_title)
                    _remoteStates.value[current]?.let {
                        setShuffle(device, it.shuffle)
                        setRepeat(device, it.repeat.toMode())
                    }
                    pause(current)
                    pick(device)
                }
                player?.playWhenReady == true -> moveTo(device)
                else -> pick(device)
            }
        }

        /** Shows and controls [device] in this device's player, leaving what plays where as it is. */
        fun control(device: String) = pick(device)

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
                if (_group.value?.memberIds?.contains(peerId) == true) sendTimeline(peerId)
            }
        }

        override fun onPeerDisconnected(peerId: String) {
            main.launch {
                _remoteStates.value -= peerId
                reconcileTarget()
                // Back in the group once it reconnects and reports it is still in it.
                removeMember(peerId)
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
                    reconcileMember(peerId, it)
                }
                message.command?.let(::handleCommand)
                message.group_join?.let { onGroupJoin(peerId) }
                message.group_leave?.let { removeMember(peerId) }
                message.group_state?.let(::onGroupState)
                message.group_sync?.let { onGroupSync(peerId, it) }
            }
        }

        // endregion

        private fun handleCommand(command: Command) {
            // In a group the change shows up through the player's hooks and goes to the other members from there.
            if (command.hasUnknownAction()) return
            val player = player ?: return
            when (command.action) {
                Action.PLAY -> player.playWhenReady = true
                Action.PAUSE -> player.playWhenReady = false
                Action.SEEK -> player.seekTo(command.position_ms)
                Action.NEXT -> player.seekToNext()
                Action.PREVIOUS -> player.seekToPrevious()
                Action.SET_VOLUME -> player.setVolume(command.volume.coerceIn(0f, 1f))
                Action.SET_SHUFFLE -> player.shuffle = command.shuffle
                Action.SET_REPEAT -> player.repeat = command.repeat.toMode()
                Action.PLAY_QUEUE -> playTracks(command.tracks.filter { it.isRemotePlayable() }, command.position_ms, command.play, command.queue_title)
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
            title: String?,
        ) {
            if (tracks.isEmpty()) return
            player?.playQueue(tracks.map { it.toMediaMetadata() }, positionMs, play, title?.takeIf(String::isNotEmpty))
        }

        // region Sync groups

        /** Leaves this device's group, if any, and joins [target]'s, or starts one with it. Only this device moves. */
        private fun joinGroupWith(target: String) {
            if (target.isEmpty() || target == ownId) return
            val current = _group.value
            if (current != null && current.id == _remoteStates.value[target]?.group_id) return
            leaveGroup()
            manager.send(target, Message(group_join = GroupJoin()))
        }

        @OptIn(ExperimentalUuidApi::class)
        private fun onGroupJoin(from: String) {
            val current = _group.value
            val group =
                when {
                    current == null -> ConnectGroup(Uuid.random().toString(), listOf(ownId, from))
                    from in current.memberIds -> current
                    else -> current.copy(memberIds = current.memberIds + from)
                }
            if (current == null) timeline = null
            setGroup(group)
            val members = Message(group_state = GroupState(group_id = group.id, member_ids = group.memberIds, joined = from))
            group.memberIds.filter { it != ownId }.forEach { manager.send(it, members) }
            // A new group plays what this device plays; an existing one goes on with its timeline.
            if (timeline == null) publishTimeline(at = 0L) else sendTimeline(from)
        }

        private fun onGroupState(state: GroupState) {
            if (ownId !in state.member_ids) return
            val current = _group.value
            when {
                // This device was let in: its own group, if any, is already left.
                state.joined == ownId && current?.id != state.group_id -> {
                    timeline = null
                    setGroup(ConnectGroup(state.group_id, state.member_ids))
                }
                current?.id == state.group_id -> setGroup(current.copy(memberIds = (current.memberIds + state.member_ids).distinct()))
            }
        }

        /** The group follows each member's own report: it is in the group when it says so, and out when it says otherwise. */
        private fun reconcileMember(
            peerId: String,
            state: DeviceState,
        ) {
            val group = _group.value ?: return
            val inGroup = state.group_id == group.id
            when {
                inGroup && peerId !in group.memberIds -> setGroup(group.copy(memberIds = group.memberIds + peerId)).also { sendTimeline(peerId) }
                !inGroup && peerId in group.memberIds -> removeMember(peerId)
            }
        }

        private fun removeMember(peerId: String) {
            val group = _group.value?.takeIf { peerId in it.memberIds } ?: return
            val rest = group.memberIds - peerId
            if (rest.size < 2) clearGroup() else setGroup(group.copy(memberIds = rest))
        }

        fun leaveGroup() {
            val group = _group.value ?: return
            group.memberIds.filter { it != ownId }.forEach { manager.send(it, Message(group_leave = GroupLeave())) }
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
                        // Fresh clock estimates for every member, whose timelines are in their clocks.
                        current.memberIds.filter { it != ownId }.forEach(manager::ping)
                        followTimeline()
                        delay(GROUP_TICK_MS)
                    }
                }
        }

        private fun clearGroup() {
            if (_group.value == null) return
            _group.value = null
            timeline = null
            groupJob?.cancel()
            groupJob = null
            publishJob?.cancel()
            speedBeforeGroup?.let { setSpeed(it) }
            speedBeforeGroup = null
            scheduleStateBroadcast()
        }

        /**
         * Makes what this device plays now the group's playback and sends it to the other members. Soon after
         * a change of the player, so that the burst of events one change causes becomes one change.
         */
        private fun publishTimeline(at: Long = PUBLISH_DEBOUNCE_MS) {
            if (_group.value == null || elapsedRealtimeMillis() < suppressForwardUntil) return
            publishJob?.cancel()
            publishJob =
                main.launch {
                    delay(at)
                    val group = _group.value ?: return@launch
                    val player = player ?: return@launch
                    val now = elapsedRealtimeMillis()
                    val queue = playableQueue(SYNC_QUEUE_SIZE)
                    if (queue.isEmpty()) return@launch
                    timeline =
                        Timeline(
                            queue = queue,
                            playing = player.playWhenReady,
                            // The group's own position: this device's offset only moves where it plays.
                            positionMs = (player.positionMs - syncOffsetMs).coerceAtLeast(0L),
                            speed = speedBeforeGroup ?: player.speed,
                            shuffle = player.shuffle,
                            repeat = player.repeat,
                            queueTitle = player.queueTitle,
                            version = ++lamport,
                            author = ownId,
                            sender = ownId,
                            senderTime = now,
                            localAnchor = now,
                        )
                    group.memberIds.filter { it != ownId }.forEach(::sendTimeline)
                }
        }

        /** Sends the group's playback as this device knows it, anchored in this device's clock. */
        private fun sendTimeline(to: String) {
            val group = _group.value ?: return
            val timeline = timeline ?: return
            refreshAnchor(timeline)
            manager.send(
                to,
                Message(
                    group_sync =
                        GroupSync(
                            group_id = group.id,
                            queue = timeline.queue,
                            playing = timeline.playing,
                            position_ms = timeline.positionMs,
                            sender_time = timeline.localAnchor,
                            speed = timeline.speed,
                            version = timeline.version,
                            author = timeline.author,
                            shuffle = timeline.shuffle,
                            repeat = timeline.repeat.toProto(),
                            queue_title = timeline.queueTitle.orEmpty(),
                        ),
                ),
            )
        }

        private fun onGroupSync(
            from: String,
            sync: GroupSync,
        ) {
            val group = _group.value ?: return
            if (group.id != sync.group_id || from !in group.memberIds) return
            lamport = maxOf(lamport, sync.version)
            val now = elapsedRealtimeMillis()
            val received =
                Timeline(
                    queue = sync.queue,
                    playing = sync.playing,
                    positionMs = sync.position_ms,
                    speed = sync.speed,
                    shuffle = sync.shuffle,
                    repeat = sync.repeat.toMode(),
                    queueTitle = sync.queue_title.takeIf(String::isNotEmpty),
                    version = sync.version,
                    author = sync.author,
                    sender = from,
                    senderTime = sync.sender_time,
                    localAnchor = now,
                )
            if (!received.isNewerThan(timeline)) return
            refreshAnchor(received)
            timeline = received
            publishJob?.cancel()
            followTimeline()
        }

        /** Maps the sender's anchor into this device's clock while there is an estimate of the sender's clock. */
        private fun refreshAnchor(timeline: Timeline) {
            if (timeline.sender == ownId) return
            val senderNow = manager.peerClock(timeline.sender)?.now() ?: return
            timeline.localAnchor = elapsedRealtimeMillis() - (senderNow - timeline.senderTime)
        }

        /** Keeps this device's player on the group's playback: a jump when far off, an inaudible speed nudge when close. */
        private fun followTimeline() {
            val timeline = timeline ?: return
            val player = player ?: return
            val first = timeline.queue.firstOrNull() ?: return
            refreshAnchor(timeline)
            val now = elapsedRealtimeMillis()
            // Positive offset plays ahead, to make up for output latency such as Bluetooth.
            val target = (timeline.positionAt(now) + syncOffsetMs).coerceAtLeast(0L)

            fun change(action: () -> Unit) {
                // The player's hooks would otherwise send this back to the group as a change of this device's own.
                suppressForwardUntil = now + SUPPRESS_FORWARD_MS
                action()
            }

            if (player.repeat != timeline.repeat) change { player.repeat = timeline.repeat }
            if (timeline.queueTitle != null && player.queueTitle != timeline.queueTitle) player.queueTitle = timeline.queueTitle
            if (player.shuffle != timeline.shuffle) change { player.shuffle = timeline.shuffle }
            if (player.currentMediaId != first.id) {
                change { if (!player.seekToItem(first.id, target)) playTracks(timeline.queue, target, timeline.playing, timeline.queueTitle) }
                setSpeed(timeline.speed)
            } else if (timeline.playing && player.isReady) {
                val drift = target - player.positionMs
                when {
                    abs(drift) > HARD_SYNC_MS -> {
                        change { player.seekTo(target) }
                        setSpeed(timeline.speed)
                    }
                    // Catch up or fall back over roughly one tick, inaudibly.
                    abs(drift) > SOFT_SYNC_MS ->
                        setSpeed(timeline.speed * (1f + (drift.toFloat() / GROUP_TICK_MS).coerceIn(-MAX_SPEED_NUDGE, MAX_SPEED_NUDGE)))
                    else -> setSpeed(timeline.speed)
                }
            } else if (!timeline.playing && abs(target - player.positionMs) > HARD_SYNC_MS) {
                change { player.seekTo(target) }
            }
            if (player.playWhenReady != timeline.playing) change { player.playWhenReady = timeline.playing }
        }

        private fun setSpeed(speed: Float) {
            val player = player ?: return
            if (player.speed != speed) player.setSpeed(speed)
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
                        group_members = group?.memberIds.orEmpty(),
                        sync_offset_ms = syncOffsetMs,
                        shuffle = player.shuffle,
                        repeat = player.repeat.toProto(),
                        queue_title = player.queueTitle.orEmpty(),
                    ),
            )
        }

        private fun queue(limit: Int): List<Track> = player?.queue(limit).orEmpty().map { it.toTrack() }

        private fun playableQueue(limit: Int = MOVE_QUEUE_SIZE) = queue(limit).filter { it.isRemotePlayable() }

        // endregion

        companion object {

            private const val STATE_DEBOUNCE_MS = 250L
            private const val STATE_QUEUE_SIZE = 50
            private const val MOVE_QUEUE_SIZE = 100
            private const val SYNC_QUEUE_SIZE = 20
            private const val GROUP_TICK_MS = 2_000L
            private const val PUBLISH_DEBOUNCE_MS = 150L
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
        is_video = isVideoSong,
        artists = artists.map { com.metrolist.music.connect.proto.Artist(id = it.id.orEmpty(), name = it.name) },
        album_id = album?.id.orEmpty(),
    )

fun Track.toMediaMetadata() =
    MediaMetadata(
        id = id,
        title = title,
        artists =
            artists
                .map { MediaMetadata.Artist(id = it.id.takeIf(String::isNotEmpty), name = it.name) }
                .ifEmpty { listOf(MediaMetadata.Artist(id = null, name = artist)) },
        duration = (duration_ms / 1000).toInt(),
        thumbnailUrl = thumbnail.takeIf(String::isNotEmpty),
        // Without an id the album could be picked but not opened.
        album = album_id.takeIf(String::isNotEmpty)?.let { MediaMetadata.Album(id = it, title = album) },
        musicVideoType = if (is_video) "MUSIC_VIDEO_TYPE_OMV" else null,
    )

fun RepeatMode.toProto() =
    when (this) {
        RepeatMode.OFF -> Repeat.REPEAT_OFF
        RepeatMode.ALL -> Repeat.REPEAT_ALL
        RepeatMode.ONE -> Repeat.REPEAT_ONE
    }

fun Repeat.toMode() =
    when (this) {
        Repeat.REPEAT_ALL -> RepeatMode.ALL
        Repeat.REPEAT_ONE -> RepeatMode.ONE
        else -> RepeatMode.OFF
    }
