/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import co.touchlab.kermit.Logger
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.music.constants.ListenTogetherSyncVolumeKey
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.elapsedRealtimeMillis
import com.metrolist.music.core.ioDispatcher
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.MediaMetadata.Album
import com.metrolist.music.models.MediaMetadata.Artist
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.playback.PlaybackState
import com.metrolist.music.playback.PlayerController
import com.metrolist.music.playback.PlayerEvent
import com.metrolist.music.playback.QueueItem
import com.metrolist.music.playback.queues.YouTubeQueue
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.joinToArtistString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

internal fun canonicalPlaybackQueue(
    currentTrack: TrackInfo,
    upcomingQueue: List<TrackInfo>,
): List<TrackInfo> =
    buildList {
        add(currentTrack)
        upcomingQueue
            .asSequence()
            .filter { it.id != currentTrack.id }
            .distinctBy { it.id }
            .forEach(::add)
    }

internal fun <T> upcomingQueueItems(
    queue: List<T>,
    currentIndex: Int,
): List<T> = if (currentIndex in queue.indices) queue.drop(currentIndex + 1) else emptyList()

private const val ACTIVE_PLAYBACK_SYNC_TOLERANCE_MS = 2_000L

internal fun shouldSeekDuringActivePlayback(
    positionDifferenceMs: Long,
    playbackReady: Boolean,
): Boolean = playbackReady && positionDifferenceMs > ACTIVE_PLAYBACK_SYNC_TOLERANCE_MS

private val PlayerController.playbackParameters get() = speed to pitch

private val log = Logger.withTag("ListenTogetherManager")

/**
 * Manager that bridges the Listen Together WebSocket client with the music player.
 * Handles syncing playback actions between connected users.
 */
class ListenTogetherManager(
        private val client: ListenTogetherClient,
        private val context: PlatformContext,
        private val artistSeparator: () -> String,
    ) {
        companion object {
            private const val SOFT_SYNC_THRESHOLD_MS = 50L
            private const val HARD_SYNC_THRESHOLD_MS = 750L
            private const val DRIFT_CORRECTION_SPEED = 0.02f
            private const val DRIFT_CHECK_INTERVAL_MS = 250L
        }

        private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

        init {
            observePreferences()
        }

        private var playerConnection: PlayerController? = null
        private var eventCollectorJob: Job? = null
        private var queueObserverJob: Job? = null
        private var volumeObserverJob: Job? = null
        private var playerEventsJob: Job? = null
        private val playerListenerRegistered get() = playerEventsJob != null

        private val syncHostVolumeEnabled = MutableStateFlow(true)
        private var lastSyncedVolume: Float? = null

        /** Set by a platform whose volume control is not the player's level (iOS uses the system volume). */
        private var reportedHostVolume: Float? = null
        private var previousMuteState: Boolean? = null
        private var muteForcedByPreference = false

        private var lastRole: RoomRole = RoomRole.NONE

        // Whether we're currently syncing (to prevent feedback loops)
        @Volatile
        private var isSyncing = false

        // Track the last state we synced to avoid duplicate events
        private var lastSyncedIsPlaying: Boolean? = null
        private var lastSyncedTrackId: String? = null

        // Track last sync action time for debouncing (prevents excessive seeking/pausing)
        private var lastSyncActionTime: Long = 0L

        // Track ID being buffered
        private var bufferingTrackId: String? = null

        // Track active sync job to cancel it if a better update arrives
        private var activeSyncJob: Job? = null
        private var driftCorrectionJob: Job? = null
        private var driftBasePlaybackParameters: Pair<Float, Float>? = null
        private var driftAppliedPlaybackParameters: Pair<Float, Float>? = null
        private var driftCorrectedPlayer: PlayerController? = null
        private var driftCorrectionGeneration = 0
        private var lastAppliedRevision = 0L
        private var queueSyncGeneration = 0
        private var queueMutationJob: Job? = null
        private var applyNextHostSnapshot = false

        // Generation ID for track changes - incremented on each new track change
        // Used to prevent old coroutines from overwriting newer track loads
        private var currentTrackGeneration: Int = 0

        // Pending sync to apply after buffering completes for guest
        private var pendingSyncState: SyncStatePayload? = null

        // Track if a buffer-complete arrived before the pending sync was ready
        private var bufferCompleteReceivedForTrack: String? = null

        // Expose client state
        val connectionState = client.connectionState
        val roomState = client.roomState
        val role = client.role
        val userId = client.userId
        val pendingJoinRequests = client.pendingJoinRequests
        val bufferingUsers = client.bufferingUsers
        val logs = client.logs
        val events = client.events
        val blockedUsernames = client.blockedUsernames
        val pendingSuggestions = client.pendingSuggestions

        val isInRoom: Boolean get() = client.isInRoom
        val isHost: Boolean get() = client.isHost
        val hasPersistedSession: Boolean get() = client.hasPersistedSession

        private fun addPlayerListener(controller: PlayerController) {
            playerEventsJob?.cancel()
            // Undispatched on the main thread, so an event is seen while allowInternalSync still has the value it was raised under.
            playerEventsJob =
                scope.launch(Dispatchers.Main.immediate) {
                    controller.events.collect { event ->
                        when (event) {
                            is PlayerEvent.PlayWhenReadyChanged -> onPlayWhenReadyChanged(event.playWhenReady)
                            is PlayerEvent.MediaItemTransition -> onMediaItemTransition(event.metadata)
                            is PlayerEvent.Seek -> onSeek(event.positionMs)
                            else -> {}
                        }
                    }
                }
        }

        private fun removePlayerListener() {
            playerEventsJob?.cancel()
            playerEventsJob = null
        }

        private fun onPlayWhenReadyChanged(playWhenReady: Boolean) {
            try {
                if (isSyncing || !isHost || !isInRoom) return

                val connection = playerConnection ?: return
                if (connection.allowInternalSync) return
                val player = connection

                log.d("Play state changed: $playWhenReady")

                // ALWAYS ensure track is synced before play/pause
                val currentTrackId = player.currentMediaId
                if (currentTrackId != null && currentTrackId != lastSyncedTrackId) {
                    log.d("[SYNC] Sending track change before play state: track = $currentTrackId")
                    player.mediaMetadata.value?.let { metadata ->
                        sendTrackChangeInternal(metadata)
                        lastSyncedTrackId = currentTrackId
                        // Reset play state since server resets IsPlaying on track change
                        lastSyncedIsPlaying = false
                    }
                    if (playWhenReady) {
                        log.d("[SYNC] Host is playing, sending PLAY after track change")
                        lastSyncedIsPlaying = true
                        client.sendPlaybackAction(
                            PlaybackActions.PLAY,
                            trackId = currentTrackId,
                            position = player.positionMs,
                        )
                    }
                    return
                }

                // Only send play/pause if track is already synced
                sendPlayState(playWhenReady, player)
            } catch (e: Exception) {
                log.e("Error in onPlayWhenReadyChanged", e)
            }
        }

        private fun sendPlayState(
            playWhenReady: Boolean,
            player: PlayerController,
        ) {
            try {
                val position = player.positionMs
                val currentTrackId = player.currentMediaId

                if (playWhenReady) {
                    log.d("Host sending PLAY at position $position (track: $currentTrackId)")
                    client.sendPlaybackAction(PlaybackActions.PLAY, trackId = currentTrackId, position = position)
                    lastSyncedIsPlaying = true
                } else if (!playWhenReady && (lastSyncedIsPlaying == true)) {
                    log.d("Host sending PAUSE at position $position (track: $currentTrackId)")
                    client.sendPlaybackAction(PlaybackActions.PAUSE, trackId = currentTrackId, position = position)
                    lastSyncedIsPlaying = false
                }
            } catch (e: Exception) {
                log.e("Error in sendPlayState", e)
            }
        }

        private fun onMediaItemTransition(mediaItem: MediaMetadata?) {
            try {
                if (isSyncing || !isHost || !isInRoom) return
                if (mediaItem == null) return

                val connection = playerConnection ?: return
                if (connection.allowInternalSync) return
                val player = connection

                val trackId = mediaItem.id
                if (trackId == lastSyncedTrackId) return

                // Get metadata and send track change
                player.mediaMetadata.value?.let { metadata ->
                    lastSyncedTrackId = trackId
                    // Reset play state tracking since server resets IsPlaying on track change
                    lastSyncedIsPlaying = false

                    log.d("Host sending track change: ${metadata.title}")
                    sendTrackChangeInternal(metadata)

                    val isPlaying = player.playWhenReady
                    if (isPlaying) {
                        log.d("Host is playing during track change, sending PLAY")
                        lastSyncedIsPlaying = true
                        client.sendPlaybackAction(
                            PlaybackActions.PLAY,
                            trackId = trackId,
                            position = player.positionMs,
                        )
                    }
                } ?: log.w("onMediaItemTransition: metadata not ready for $trackId; lastSyncedTrackId unchanged")
            } catch (e: Exception) {
                log.e("Error in onMediaItemTransition", e)
            }
        }

        private fun onSeek(positionMs: Long) {
            try {
                if (isSyncing || !isHost || !isInRoom) return
                if (playerConnection?.allowInternalSync == true) return

                val trackId = playerConnection?.currentMediaId
                log.d("Host sending SEEK to $positionMs (track: $trackId)")
                client.sendPlaybackAction(PlaybackActions.SEEK, trackId = trackId, position = positionMs)
            } catch (e: Exception) {
                log.e("Error in onSeek", e)
            }
        }

        /**
         * Set the player connection for playback sync.
         * Should be called when PlayerController is available.
         */
        fun setPlayerConnection(connection: PlayerController?) {
            log.d("setPlayerConnection: ${connection != null}, isInRoom: $isInRoom")

            try {
                // Remove old listener and callback safely
                val oldConnection = playerConnection
                if (playerListenerRegistered && oldConnection != null) {
                    try {
                        removePlayerListener()
                    } catch (e: Exception) {
                        log.e("Error removing old player listener", e)
                    }
                }
                oldConnection?.shouldBlockPlaybackChanges = null
                oldConnection?.onSkipPrevious = null
                oldConnection?.onSkipNext = null
                oldConnection?.onRestartSong = null

                cancelDriftCorrection()
                invalidatePendingQueueMutations()

                playerConnection = connection

                // Set up playback blocking for guests
                connection?.shouldBlockPlaybackChanges = {
                    // Block if we're in a room as a guest (not host)
                    isInRoom && !isHost
                }

                // Add listener if in room
                if (connection != null && isInRoom) {
                    try {
                        addPlayerListener(connection)
                        log.d("Added player listener for room sync")
                    } catch (e: Exception) {
                        log.e("Failed to add player listener", e)
                    }

                    // Hook up restart action
                    connection.onRestartSong = {
                        try {
                            if (isHost && !isSyncing) {
                                val trackId = connection.currentMediaId
                                log.d("Host Restart Song triggered (sending 1ms as 0ms workaround, track: $trackId)")
                                client.sendPlaybackAction(PlaybackActions.SEEK, trackId = trackId, position = 1L)
                            }
                        } catch (e: Exception) {
                            log.e("Error in onRestartSong", e)
                        }
                    }
                }

                // Start/stop queue observation based on role
                if (connection != null && isInRoom && isHost) {
                    startQueueSyncObservation()
                    startHeartbeat()
                    startVolumeSyncObservation()
                } else {
                    stopQueueSyncObservation()
                    stopHeartbeat()
                    stopVolumeSyncObservation()
                }
                if (connection != null && oldConnection !== connection && isInRoom && (!isHost || oldConnection != null)) {
                    applyNextHostSnapshot = isHost
                    client.requestSync()
                }
                updateGuestMuteState()
            } catch (e: Exception) {
                log.e("Error in setPlayerConnection", e)
            }
        }

        private fun observePreferences() {
            scope.launch {
                context.dataStore.data
                    .map { it[ListenTogetherSyncVolumeKey] ?: true }
                    .distinctUntilChanged()
                    .collect { enabled ->
                        syncHostVolumeEnabled.value = enabled
                    }
            }
        }

        /**
         * Initialize event collection. Should be called once at app start.
         */
        fun initialize() {
            log.d("Initializing ListenTogetherManager")
            eventCollectorJob?.cancel()
            eventCollectorJob =
                scope.launch {
                    client.events.collect { event ->
                        try {
                            log.d("Received event: $event")
                            handleEvent(event)
                        } catch (e: Exception) {
                            log.e("Error handling event: $event", e)
                        }
                    }
                }

            // Role change listener
            scope.launch {
                role.collect { newRole ->
                    try {
                        val previousRole = lastRole
                        lastRole = newRole

                        val wasHost = previousRole == RoomRole.HOST
                        if (newRole == RoomRole.HOST && !wasHost) {
                            val connection = playerConnection
                            if (connection != null) {
                                log.d("Role changed to HOST, starting sync services")
                                startQueueSyncObservation()
                                startHeartbeat()
                                startVolumeSyncObservation()
                                // Re-register listener if needed
                                if (!playerListenerRegistered) {
                                    try {
                                        addPlayerListener(connection)
                                    } catch (e: Exception) {
                                        log.e("Failed to add player listener on role change", e)
                                    }
                                }
                            }
                        } else if (newRole != RoomRole.HOST && wasHost) {
                            log.d("Role changed from HOST, stopping sync services")
                            stopQueueSyncObservation()
                            stopHeartbeat()
                            stopVolumeSyncObservation()
                        }
                        updateGuestMuteState()
                    } catch (e: Exception) {
                        log.e("Error in role change handler", e)
                    }
                }
            }
        }

        private fun handleEvent(event: ListenTogetherEvent) {
            when (event) {
                is ListenTogetherEvent.Connected -> {
                    log.d("Connected to server with userId: ${event.userId}")
                }

                is ListenTogetherEvent.RoomCreated -> {
                    log.d("Room created: ${event.roomCode}")
                    try {
                        // Register player listener for host
                        val connection = playerConnection
                        val player = connection
                        if (player != null && !playerListenerRegistered) {
                            try {
                                addPlayerListener(player)
                                log.d("Added player listener as host")
                            } catch (e: Exception) {
                                log.e("Failed to add player listener on room create", e)
                            }
                        }
                        // Initialize sync state
                        lastSyncedIsPlaying = player?.playWhenReady
                        lastSyncedTrackId = player?.currentMediaId

                        // If there's already a track loaded, send it to the server
                        player?.mediaMetadata?.value?.let { metadata ->
                            log.d("Room created with existing track: ${metadata.title}")
                            // Send track change so server has the current track info
                            sendTrackChangeInternal(metadata)
                            // WebSocket sends from one client are ordered, so PLAY can follow immediately.
                            val isPlaying = player.playWhenReady
                            if (isPlaying) {
                                lastSyncedIsPlaying = true
                                log.d("Host already playing on room create, sending PLAY")
                                client.sendPlaybackAction(
                                    PlaybackActions.PLAY,
                                    trackId = metadata.id,
                                    position = player.positionMs,
                                )
                            }
                        }
                        startQueueSyncObservation()
                        startHeartbeat()
                        startVolumeSyncObservation()
                    } catch (e: Exception) {
                        log.e("Error handling RoomCreated event", e)
                    }
                }

                is ListenTogetherEvent.JoinApproved -> {
                    log.d("Join approved for room: ${event.roomCode}")
                    // Save current mute state before joining as guest so we can restore it on leave
                    saveMuteStateOnJoin()
                    lastAppliedRevision = event.state.revision
                    // Apply the full initial state including queue
                    applyPlaybackState(
                        currentTrack = event.state.currentTrackOrNull,
                        isPlaying = event.state.isPlaying,
                        position = event.state.position,
                        queue = event.state.queue,
                        effectiveAtServerTime = event.state.lastUpdate,
                        // bypassBuffer=false (default) for initial join buffer sync
                    )
                    applyHostVolumeIfNeeded(event.state.volume)
                    updateGuestMuteState()
                }

                is ListenTogetherEvent.PlaybackSync -> {
                    log.d("PlaybackSync received: ${event.action.action}")
                    // Guests handle all sync actions. Host should also apply queue ops.
                    val actionType = event.action.action
                    val isQueueOp =
                        actionType == PlaybackActions.QUEUE_ADD ||
                            actionType == PlaybackActions.QUEUE_REMOVE ||
                            actionType == PlaybackActions.QUEUE_CLEAR
                    if (!isHost || isQueueOp) {
                        handlePlaybackSync(event.action)
                    }
                }

                is ListenTogetherEvent.UserJoined -> {
                    log.d("[SYNC] User joined: ${event.username}")
                }

                is ListenTogetherEvent.BufferWait -> {
                    log.d("BufferWait: waiting for ${event.waitingFor.size} users")
                }

                is ListenTogetherEvent.BufferComplete -> {
                    log.d("BufferComplete for track: ${event.trackId}")
                    if (!isHost && bufferingTrackId == event.trackId) {
                        bufferCompleteReceivedForTrack = event.trackId
                        applyPendingSyncIfReady()
                    }
                }

                is ListenTogetherEvent.SyncStateReceived -> {
                    log.d(
                            "SyncStateReceived: playing=${event.state.isPlaying}, pos=${event.state.position}, track=${event.state.currentTrackOrNull?.id}",
                        )
                    if (!isHost || applyNextHostSnapshot) {
                        val forceFullState = applyNextHostSnapshot
                        applyNextHostSnapshot = false
                        handleSyncState(event.state, forceFullState)
                    }
                }

                is ListenTogetherEvent.Kicked -> {
                    log.d("Kicked from room: ${event.reason}")
                    cleanup()
                }

                is ListenTogetherEvent.Disconnected -> {
                    log.d("Disconnected from server")
                    // Don't cleanup on disconnect - we might reconnect
                    // cleanup() is called when leaving room intentionally or when kicked
                }

                is ListenTogetherEvent.Reconnecting -> {
                    log.d("Reconnecting: attempt ${event.attempt}/${event.maxAttempts}")
                }

                is ListenTogetherEvent.Reconnected -> {
                    log.d("Reconnected to room: ${event.roomCode}, isHost: ${event.isHost}")
                    try {
                        // Re-register player listener
                        val connection = playerConnection
                        val player = connection
                        if (player != null && !playerListenerRegistered) {
                            try {
                                addPlayerListener(player)
                                log.d("Re-added player listener after reconnect")
                            } catch (e: Exception) {
                                log.e("Failed to re-add player listener after reconnect", e)
                            }
                        }

                        // Sync state based on role
                        if (event.isHost) {
                            // Host: only send sync if necessary
                            lastSyncedIsPlaying = player?.playWhenReady
                            lastSyncedTrackId = player?.currentMediaId

                            val currentMetadata = player?.mediaMetadata?.value
                            if (currentMetadata != null) {
                                // Check if server already has the right track (from event.state)
                                val serverTrackId = event.state.currentTrackOrNull?.id
                                if (serverTrackId != currentMetadata.id) {
                                    log.d(
                                            "Reconnected as host, server track ($serverTrackId) differs from local (${currentMetadata.id}), syncing",
                                        )
                                    sendTrackChangeInternal(currentMetadata)
                                } else {
                                    log.d("Reconnected as host, server already has current track $serverTrackId")
                                }

                                if (player.playWhenReady) {
                                    val pos = player.positionMs
                                    val trackId = player.currentMediaId
                                    log.d("Reconnected host is playing, sending PLAY at $pos (track: $trackId)")
                                    client.sendPlaybackAction(PlaybackActions.PLAY, trackId = trackId, position = pos)
                                }
                            }
                        } else {
                            // Guest: ALWAYS sync to host's state after reconnection
                            log.d("Reconnected as guest, syncing to host's current state")
                            lastAppliedRevision = event.state.revision
                            applyPlaybackState(
                                currentTrack = event.state.currentTrackOrNull,
                                isPlaying = event.state.isPlaying,
                                position = event.state.position,
                                queue = event.state.queue,
                                effectiveAtServerTime = event.state.lastUpdate,
                                bypassBuffer = true, // Reconnect: bypass buffer protocol
                            )
                            applyHostVolumeIfNeeded(event.state.volume)
                        }
                    } catch (e: Exception) {
                        log.e("Error handling Reconnected event", e)
                    }
                }

                is ListenTogetherEvent.UserReconnected -> {
                    log.d("User reconnected: ${event.username}")
                    // No action needed - reconnected user already synced via reconnect state
                }

                is ListenTogetherEvent.UserDisconnected -> {
                    log.d("User temporarily disconnected: ${event.username}")
                    // User might reconnect, no action needed
                }

                is ListenTogetherEvent.HostChanged -> {
                    log.d("Host changed: new host is ${event.newHostName} (${event.newHostId})")
                    val wasHost = isHost
                    val nowIsHost = event.newHostId == userId.value

                    if (wasHost && !nowIsHost) {
                        // Lost host role
                        log.d("Local user lost host role")
                        stopQueueSyncObservation()
                        stopVolumeSyncObservation()
                        if (playerListenerRegistered) {
                            removePlayerListener()
                        }
                        // Restore guest mute state since we're now a guest
                        updateGuestMuteState()
                    } else if (!wasHost && nowIsHost) {
                        // Gained host role
                        log.d("Local user gained host role")
                        updateGuestMuteState() // This will restore mute state since we're now host

                        // Register player listener
                        val connection = playerConnection
                        val player = connection
                        if (player != null && !playerListenerRegistered) {
                            try {
                                addPlayerListener(player)
                                log.d("Added player listener as new host")
                            } catch (e: Exception) {
                                log.e("Failed to add player listener on host transfer", e)
                            }
                        }

                        // Start the queue and volume sync observations now that we're host
                        startQueueSyncObservation()
                        startVolumeSyncObservation()

                        // Send current player state to guests
                        val metadata = player?.mediaMetadata?.value
                        if (metadata != null) {
                            log.d("New host sending current track: ${metadata.title}")
                            sendTrackChangeInternal(metadata)

                            if (player.playWhenReady) {
                                log.d("New host is playing, sending PLAY")
                                client.sendPlaybackAction(
                                    PlaybackActions.PLAY,
                                    trackId = metadata.id,
                                    position = player.positionMs,
                                )
                            }
                        }
                    }
                }

                is ListenTogetherEvent.ConnectionError -> {
                    log.e("Connection error: ${event.error}")
                    cleanup()
                }

                else -> { /* Other events handled by UI */ }
            }
        }

        private fun cleanup() {
            if (lastRole == RoomRole.GUEST) {
                restoreGuestMuteState()
            }
            if (playerListenerRegistered) {
                removePlayerListener()
            }
            stopQueueSyncObservation()
            stopHeartbeat()
            stopVolumeSyncObservation()
            cancelDriftCorrection()
            // Note: Don't clear shouldBlockPlaybackChanges callback - it checks isInRoom dynamically
            lastSyncedIsPlaying = null
            lastSyncedTrackId = null
            bufferingTrackId = null
            isSyncing = false
            bufferCompleteReceivedForTrack = null
            lastRole = RoomRole.NONE
            lastSyncActionTime = 0L // Reset sync debouncing
            lastAppliedRevision = 0L
            applyNextHostSnapshot = false
            invalidatePendingQueueMutations()
            ++currentTrackGeneration // Increment to invalidate any pending track-change coroutines
        }

        private fun updateGuestMuteState() {
            // Guests are no longer forced to mute - they can hear the music too
            val connection = playerConnection ?: return
            // Just restore any previously forced mute state (should typically be none)
            restoreGuestMuteState()
        }

        /**
         * Save the current mute state when joining a room as guest.
         * This allows us to restore it when leaving the room.
         */
        private fun saveMuteStateOnJoin() {
            val connection = playerConnection ?: return
            // Only save if we haven't already saved (avoid overwriting on role changes)
            if (previousMuteState == null) {
                previousMuteState = connection.isMuted.value
                log.d("Saved mute state on join: $previousMuteState")
            }
        }

        /**
         * Restore the mute state that was saved when joining the room.
         * This is called when leaving the room to ensure the user's
         * mute preference is restored to what it was before joining Listen Together.
         */
        private fun restoreGuestMuteState() {
            val connection = playerConnection ?: return
            val savedState = previousMuteState

            if (savedState != null) {
                log.d("Restoring mute state on leave: was muted=$savedState, currently muted=${connection.isMuted.value}")
                connection.setMuted(savedState)
            } else {
                // No saved state means we never properly saved (e.g., player wasn't ready on join)
                // In this case, if currently muted, unmute as a fallback
                if (connection.isMuted.value) {
                    log.d("No saved mute state on leave, unmuting player as fallback")
                    connection.setMuted(false)
                }
            }

            previousMuteState = null
            muteForcedByPreference = false
        }

        private fun applyHostVolumeIfNeeded(volume: Float?) {
            if (!syncHostVolumeEnabled.value || isHost || !isInRoom) return
            val connection = playerConnection ?: return
            val target = volume?.coerceIn(0f, 1f) ?: return
            connection.setVolume(target)
        }

        private fun cancelDriftCorrection() {
            driftCorrectionGeneration++
            driftCorrectionJob?.cancel()
            driftCorrectionJob = null
            restoreDriftCorrectionSpeed()
        }

        private fun restoreDriftCorrectionSpeed() {
            val player = driftCorrectedPlayer
            val parameters = driftBasePlaybackParameters
            val appliedParameters = driftAppliedPlaybackParameters
            if (player != null && parameters != null && appliedParameters != null && player.playbackParameters == appliedParameters) {
                player.setPlaybackSpeed(parameters.first, parameters.second)
            }
            driftBasePlaybackParameters = null
            driftAppliedPlaybackParameters = null
            driftCorrectedPlayer = null
        }

        private fun invalidatePendingQueueMutations() {
            queueSyncGeneration++
            queueMutationJob?.cancel()
            queueMutationJob = null
        }

        private fun enqueueQueueMutation(
            generation: Int,
            mutation: suspend () -> Unit,
        ) {
            val previous = queueMutationJob
            queueMutationJob =
                scope.launch {
                    previous?.join()
                    if (generation != queueSyncGeneration) return@launch
                    mutation()
                }
        }

        private fun applyCanonicalUpcomingQueue(
            connection: PlayerController,
            queue: List<TrackInfo>,
            queueTitle: String?,
        ) {
            invalidatePendingQueueMutations()
            if (playerConnection !== connection) return

            val player = connection
            val state = roomState.value
            val currentTrack = state?.currentTrackOrNull
            if (currentTrack != null && player.currentMediaId != currentTrack.id) {
                applyPlaybackState(
                    currentTrack = currentTrack,
                    isPlaying = state.isPlaying,
                    position = state.position,
                    queue = queue,
                    queueTitle = queueTitle,
                    effectiveAtServerTime = state.lastUpdate,
                    bypassBuffer = true,
                )
                return
            }

            val currentIndex = player.currentMediaItemIndex.value
            if (currentIndex < 0) return
            val mediaItems =
                currentTrack
                    ?.let { canonicalPlaybackQueue(it, queue).drop(1) }
                    .orEmpty()
                    .asSequence()
                    .map { it.toMediaMetadata() }
                    .toList()

            connection.allowInternalSync = true
            try {
                player.setShuffle(false)
                if (player.itemCount > currentIndex + 1) {
                    player.removeItems(currentIndex + 1, player.itemCount)
                }
                if (mediaItems.isNotEmpty()) {
                    player.insertItems(currentIndex + 1, mediaItems)
                }
                if (queueTitle != null) {
                    connection.setQueueTitle(queueTitle)
                }
            } finally {
                connection.allowInternalSync = false
            }
        }

        private fun startDriftCorrection(
            connection: PlayerController,
            trackId: String?,
            position: Long,
            effectiveAtServerTime: Long?,
        ) {
            cancelDriftCorrection()
            val player = connection
            if (!player.playWhenReady || effectiveAtServerTime == null || client.serverTimeNow() == null) return

            val baseParameters = player.playbackParameters
            driftBasePlaybackParameters = baseParameters
            driftCorrectedPlayer = player
            val generation = driftCorrectionGeneration
            driftCorrectionJob =
                scope.launch {
                    while (
                        generation == driftCorrectionGeneration &&
                        playerConnection === connection &&
                        !isHost &&
                        player.playWhenReady &&
                        (trackId == null || player.currentMediaId == trackId)
                    ) {
                        val target = client.positionAtServerTime(position, effectiveAtServerTime, isPlaying = true)
                        val drift = target - player.positionMs
                        val absoluteDrift = kotlin.math.abs(drift)
                        if (absoluteDrift <= SOFT_SYNC_THRESHOLD_MS) break
                        if (absoluteDrift >= HARD_SYNC_THRESHOLD_MS) {
                            connection.seekTo(target)
                            break
                        }

                        val appliedParameters = driftAppliedPlaybackParameters
                        if (appliedParameters != null && player.playbackParameters != appliedParameters) break
                        val multiplier = if (drift > 0L) 1f + DRIFT_CORRECTION_SPEED else 1f - DRIFT_CORRECTION_SPEED
                        val correctedParameters = baseParameters.copy(first = baseParameters.first * multiplier)
                        player.setPlaybackSpeed(correctedParameters.first, correctedParameters.second)
                        driftAppliedPlaybackParameters = correctedParameters
                        delay(DRIFT_CHECK_INTERVAL_MS)
                    }

                    if (generation == driftCorrectionGeneration) {
                        restoreDriftCorrectionSpeed()
                        driftCorrectionJob = null
                    }
                }
        }

        private fun applyPendingSyncIfReady() {
            val pending = pendingSyncState ?: return
            val pendingTrackId = pending.currentTrackOrNull?.id ?: bufferingTrackId ?: return
            val completeForTrack = bufferCompleteReceivedForTrack

            if (completeForTrack != pendingTrackId) return

            val connection = playerConnection ?: return
            val player = connection

            log.d("Applying pending sync: track=$pendingTrackId, pos=${pending.position}, play=${pending.isPlaying}")
            isSyncing = true

            val targetPos =
                client.positionAtServerTime(
                    pending.position,
                    pending.lastUpdate.takeIf { it > 0L },
                    pending.isPlaying,
                )
            val posDiff = kotlin.math.abs(player.positionMs - targetPos)
            val willPlay = pending.isPlaying

            if (posDiff > SOFT_SYNC_THRESHOLD_MS) {
                log.d("Applying pending sync: seeking ${player.positionMs} -> $targetPos (diff ${posDiff}ms)")
                connection.seekTo(targetPos)
            }

            // Apply play/pause state only if it needs to change
            if (willPlay && !player.playWhenReady) {
                log.d("Applying pending sync: starting playback")
                connection.play()
            } else if (!willPlay && player.playWhenReady) {
                log.d("Applying pending sync: pausing playback")
                connection.pause()
            }
            if (willPlay) {
                startDriftCorrection(connection, pendingTrackId, pending.position, pending.lastUpdate.takeIf { it > 0L })
            } else {
                cancelDriftCorrection()
            }

            scope.launch {
                delay(200)
                isSyncing = false
            }

            bufferingTrackId = null
            pendingSyncState = null
            bufferCompleteReceivedForTrack = null
        }

        /**
         * True when the host attached a [PlaybackActionPayload.trackId] and the local player
         * is not on that item (or has no item). Prevents PLAY/PAUSE/SEEK from adjusting the wrong song.
         */
        private fun guestNeedsTrackReconcile(
            actionTrackId: String?,
            localMediaId: String?,
        ): Boolean {
            val expected = actionTrackId?.takeIf { it.isNotEmpty() } ?: return false
            return localMediaId == null || localMediaId != expected
        }

        /**
         * Reload guest playback from [roomState] when it matches [expectedTrackId], else ask the server.
         */
        private fun reconcileGuestToHostTrack(
            expectedTrackId: String,
            wantPlaying: Boolean,
            positionMs: Long,
        ) {
            val snapshot = roomState.value
            val serverTrack = snapshot?.currentTrackOrNull
            val queue = snapshot?.queue?.takeIf { it.isNotEmpty() }
            if (serverTrack?.id == expectedTrackId) {
                log.w("Guest: wrong local track — reloading ${serverTrack.title} from room state")
                applyPlaybackState(
                    currentTrack = serverTrack,
                    isPlaying = wantPlaying,
                    position = positionMs,
                    queue = queue,
                    bypassBuffer = true,
                )
            } else {
                log.w(
                        "Guest: track mismatch (PLAY/PAUSE expected id=$expectedTrackId, room has ${serverTrack?.id}) — requestSync",
                    )
                client.requestSync()
            }
        }

        private fun handlePlaybackSync(action: PlaybackActionPayload) {
            if (action.revision > 0L && action.revision < lastAppliedRevision) {
                log.d("Ignoring stale playback revision ${action.revision} < $lastAppliedRevision")
                return
            }
            lastAppliedRevision = maxOf(lastAppliedRevision, action.revision)
            val connection = playerConnection
            if (connection == null) {
                log.w("Cannot sync playback - no player connection")
                return
            }
            val player = connection
            val actionPosition = action.positionOrNull
            val actionTrackId = action.trackIdOrNull
            val actionTrackInfo = action.trackInfoOrNull
            val actionServerTime = action.serverTimeOrNull
            val actionQueueTitle = action.queueTitleOrNull

            log.d("Handling playback sync: ${action.action}, position: $actionPosition")

            isSyncing = true

            try {
                when (action.action) {
                    PlaybackActions.PLAY -> {
                        val basePos = actionPosition ?: 0L
                        val now = elapsedRealtimeMillis()
                        val adjustedPos = client.positionAtServerTime(basePos, actionServerTime, isPlaying = true)

                        log.d("Guest: PLAY at position $adjustedPos, currently playing=${player.playWhenReady}")

                        val playTarget = actionTrackId
                        if (bufferingTrackId != null &&
                            playTarget != null &&
                            playTarget != bufferingTrackId
                        ) {
                            log.w("Guest: PLAY targets $playTarget but was buffering $bufferingTrackId — switching")
                            pendingSyncState = null
                            bufferCompleteReceivedForTrack = null
                            bufferingTrackId = null
                            reconcileGuestToHostTrack(playTarget, wantPlaying = true, positionMs = adjustedPos)
                            lastSyncActionTime = now
                            return
                        }

                        if (bufferingTrackId != null) {
                            pendingSyncState =
                                (
                                    pendingSyncState ?: SyncStatePayload(
                                        currentTrack = roomState.value?.currentTrackOrNull,
                                        isPlaying = true,
                                        position = basePos,
                                        lastUpdate = actionServerTime ?: 0L,
                                        revision = action.revision,
                                    )
                                ).copy(
                                    isPlaying = true,
                                    position = basePos,
                                    lastUpdate = actionServerTime ?: 0L,
                                    revision = action.revision,
                                )
                            applyPendingSyncIfReady()
                            return
                        }

                        if (guestNeedsTrackReconcile(playTarget, player.currentMediaId)) {
                            reconcileGuestToHostTrack(playTarget!!, wantPlaying = true, positionMs = adjustedPos)
                            lastSyncActionTime = now
                            return
                        }

                        val posDiff = kotlin.math.abs(player.positionMs - adjustedPos)
                        val alreadyPlaying = player.playWhenReady
                        if (alreadyPlaying) {
                            // PLAY is also the host heartbeat, so ordinary drift must not interrupt playback.
                            if (shouldSeekDuringActivePlayback(posDiff, player.state.value == PlaybackState.READY)) {
                                cancelDriftCorrection()
                                log.d("Guest: hard sync ${player.positionMs} -> $adjustedPos (diff ${posDiff}ms)")
                                connection.seekTo(adjustedPos)
                            }
                        } else {
                            cancelDriftCorrection()
                            if (posDiff > SOFT_SYNC_THRESHOLD_MS) {
                                connection.seekTo(adjustedPos)
                            }
                            connection.play()
                        }
                        lastSyncActionTime = now
                    }

                    PlaybackActions.PAUSE -> {
                        val pos = actionPosition ?: 0L
                        val now = elapsedRealtimeMillis()
                        cancelDriftCorrection()

                        log.d("Guest: PAUSE at position $pos, currently playing=${player.playWhenReady}")

                        val pauseTarget = actionTrackId
                        if (bufferingTrackId != null &&
                            pauseTarget != null &&
                            pauseTarget != bufferingTrackId
                        ) {
                            pendingSyncState = null
                            bufferCompleteReceivedForTrack = null
                            bufferingTrackId = null
                            reconcileGuestToHostTrack(pauseTarget, wantPlaying = false, positionMs = pos)
                            lastSyncActionTime = now
                            return
                        }

                        if (bufferingTrackId != null) {
                            pendingSyncState =
                                (
                                    pendingSyncState ?: SyncStatePayload(
                                        currentTrack = roomState.value?.currentTrackOrNull,
                                        isPlaying = false,
                                        position = pos,
                                        lastUpdate = actionServerTime ?: 0L,
                                        revision = action.revision,
                                    )
                                ).copy(
                                    isPlaying = false,
                                    position = pos,
                                    lastUpdate = actionServerTime ?: 0L,
                                    revision = action.revision,
                                )
                            applyPendingSyncIfReady()
                            return
                        }

                        if (guestNeedsTrackReconcile(pauseTarget, player.currentMediaId)) {
                            reconcileGuestToHostTrack(pauseTarget!!, wantPlaying = false, positionMs = pos)
                            lastSyncActionTime = now
                            return
                        }

                        val posDiff = kotlin.math.abs(player.positionMs - pos)
                        if (player.playWhenReady) {
                            log.d("Guest: Pausing playback")
                            connection.pause()
                        }

                        if (posDiff > SOFT_SYNC_THRESHOLD_MS) {
                            log.d("Guest: PAUSE seeking ${player.positionMs} -> $pos (diff ${posDiff}ms)")
                            connection.seekTo(pos)
                        }
                        lastSyncActionTime = now
                    }

                    PlaybackActions.SEEK -> {
                        val pos = actionPosition ?: 0L
                        val now = elapsedRealtimeMillis()
                        val playing = roomState.value?.isPlaying == true
                        val adjustedPos = client.positionAtServerTime(pos, actionServerTime, playing)

                        val seekTarget = actionTrackId
                        if (bufferingTrackId != null && (seekTarget == null || seekTarget == bufferingTrackId)) {
                            pendingSyncState =
                                (pendingSyncState ?: SyncStatePayload(
                                    currentTrack = roomState.value?.currentTrackOrNull,
                                    isPlaying = playing,
                                    position = pos,
                                    lastUpdate = actionServerTime ?: 0L,
                                    revision = action.revision,
                                )).copy(
                                    position = pos,
                                    lastUpdate = actionServerTime ?: 0L,
                                    revision = action.revision,
                                )
                            return
                        }
                        if (guestNeedsTrackReconcile(seekTarget, player.currentMediaId)) {
                            if (seekTarget != null) {
                                reconcileGuestToHostTrack(
                                    seekTarget,
                                    wantPlaying = player.playWhenReady,
                                    positionMs = adjustedPos,
                                )
                            } else {
                                client.requestSync()
                            }
                            lastSyncActionTime = now
                            return
                        }

                        cancelDriftCorrection()
                        if (kotlin.math.abs(player.positionMs - adjustedPos) > SOFT_SYNC_THRESHOLD_MS) {
                            connection.seekTo(adjustedPos)
                        }
                        if (playing) {
                            startDriftCorrection(connection, seekTarget, pos, actionServerTime)
                        }
                        lastSyncActionTime = now
                    }

                    PlaybackActions.CHANGE_TRACK -> {
                        cancelDriftCorrection()
                        actionTrackInfo?.let { track ->
                            log.d("Guest: CHANGE_TRACK to ${track.title}, queue size=${action.queue?.size}")

                            // Reset sync debounce timer on track change - this is a fresh sync cycle
                            lastSyncActionTime = 0L

                            // If we have a queue, use it! This is the "smart" sync path.
                            if (action.revision > 0L || !action.queue.isNullOrEmpty()) {
                                val queueTitle = actionQueueTitle
                                applyPlaybackState(
                                    currentTrack = track,
                                    isPlaying = false, // Will be updated by subsequent PLAY or pending sync
                                    position = 0,
                                    queue = action.queue.orEmpty(),
                                    queueTitle = queueTitle,
                                )
                            } else {
                                // Fallback to old behavior (network fetch) if no queue provided
                                bufferingTrackId = track.id
                                syncToTrack(track, false, 0)
                            }
                        }
                    }

                    PlaybackActions.SKIP_NEXT -> {
                        log.d("Guest: SKIP_NEXT")
                        connection.seekToNext()
                    }

                    PlaybackActions.SKIP_PREV -> {
                        log.d("Guest: SKIP_PREV")
                        connection.seekToPrevious()
                    }

                    PlaybackActions.QUEUE_ADD -> {
                        val track = actionTrackInfo
                        if (action.revision > 0L) {
                            applyCanonicalUpcomingQueue(connection, action.queue.orEmpty(), actionQueueTitle)
                        } else if (track == null) {
                            log.w("QUEUE_ADD missing trackInfo")
                        } else {
                            log.d("Guest: QUEUE_ADD ${track.title}, insertNext=${action.insertNext == true}")
                            val actionQueueGeneration = queueSyncGeneration
                            enqueueQueueMutation(actionQueueGeneration) {
                                val result = withContext(ioDispatcher) { YouTube.queue(listOf(track.id)) }
                                if (queueSyncGeneration != actionQueueGeneration || playerConnection !== connection) {
                                    return@enqueueQueueMutation
                                }
                                result.onSuccess { list ->
                                    val mediaItem =
                                        list
                                            .firstOrNull()
                                            ?.toMediaMetadata()
                                            ?.copy(
                                                suggestedBy = track.suggestedBy.takeIf(String::isNotEmpty),
                                            )
                                    if (mediaItem != null) {
                                        connection.allowInternalSync = true
                                        try {
                                            if (action.insertNext == true) {
                                                connection.playNext(listOf(mediaItem))
                                            } else {
                                                connection.addToQueue(listOf(mediaItem))
                                            }
                                        } finally {
                                            connection.allowInternalSync = false
                                        }
                                    } else {
                                        log.w("QUEUE_ADD failed to resolve media item for ${track.id}")
                                    }
                                }.onFailure {
                                    log.e("QUEUE_ADD metadata fetch failed", it)
                                }
                            }
                        }
                    }

                    PlaybackActions.QUEUE_REMOVE -> {
                        val removeId = actionTrackId
                        if (action.revision > 0L) {
                            applyCanonicalUpcomingQueue(connection, action.queue.orEmpty(), actionQueueTitle)
                        } else if (removeId.isNullOrEmpty()) {
                            log.w("QUEUE_REMOVE missing trackId")
                        } else {
                            val actionQueueGeneration = queueSyncGeneration
                            enqueueQueueMutation(actionQueueGeneration) {
                                if (playerConnection !== connection) return@enqueueQueueMutation
                                val startIndex = player.currentMediaItemIndex.value + 1
                                var removeIndex = -1
                                val total = player.itemCount
                                for (i in startIndex until total) {
                                    val id = player.itemAt(i)?.id
                                    if (id == removeId) {
                                        removeIndex = i
                                        break
                                    }
                                }
                                if (removeIndex >= 0) {
                                    log.d("Guest: QUEUE_REMOVE index=$removeIndex id=$removeId")
                                    player.removeItems(removeIndex, removeIndex + 1)
                                } else {
                                    log.w("QUEUE_REMOVE id not found in queue: $removeId")
                                }
                            }
                        }
                    }

                    PlaybackActions.QUEUE_CLEAR -> {
                        if (action.revision > 0L) {
                            applyCanonicalUpcomingQueue(connection, action.queue.orEmpty(), actionQueueTitle)
                        } else {
                            val actionQueueGeneration = queueSyncGeneration
                            enqueueQueueMutation(actionQueueGeneration) {
                                if (playerConnection !== connection) return@enqueueQueueMutation
                                val currentIndex = player.currentMediaItemIndex.value
                                val count = player.itemCount
                                val itemsAfter = count - (currentIndex + 1)
                                if (itemsAfter > 0) {
                                    log.d("Guest: QUEUE_CLEAR removing $itemsAfter items after current")
                                    player.removeItems(currentIndex + 1, count - (currentIndex + 1))
                                }
                            }
                        }
                    }

                    PlaybackActions.SET_VOLUME -> {
                        applyHostVolumeIfNeeded(action.volumeOrNull)
                    }

                    PlaybackActions.SYNC_QUEUE -> {
                        invalidatePendingQueueMutations()
                        val queue = action.queue
                        val queueTitle = actionQueueTitle
                        if (queue != null) {
                            log.d("Guest: SYNC_QUEUE size=${queue.size}")
                            if (action.revision > 0L) {
                                applyCanonicalUpcomingQueue(connection, queue, queueTitle)
                                return
                            }
                            // Cancel any pending "smart" sync (e.g. YouTube radio fetch) in favor of this authoritative queue
                            activeSyncJob?.cancel()

                            if (playerConnection !== connection) return
                            val player = connection

                            val mediaItems =
                                queue.map { track ->
                                    track.toMediaMetadata()
                                }

                            val currentId = player.currentMediaId
                            var newIndex = -1
                            if (currentId != null) {
                                newIndex = mediaItems.indexOfFirst { it.id == currentId }
                            }

                            val currentPos = player.positionMs
                            val wasPlaying = player.playWhenReady && player.state.value == PlaybackState.READY

                            connection.allowInternalSync = true
                            try {
                                if (newIndex != -1) {
                                    player.setQueue(mediaItems, newIndex, currentPos)
                                } else {
                                    val hostCurrentId = roomState.value?.currentTrackOrNull?.id
                                    val hostIdx =
                                        if (hostCurrentId != null) {
                                            mediaItems.indexOfFirst { it.id == hostCurrentId }
                                        } else {
                                            -1
                                        }
                                    val hostPos = roomState.value?.position?.coerceAtLeast(0L) ?: 0L
                                    if (hostIdx >= 0) {
                                        log.d("SYNC_QUEUE: aligning to host current index=$hostIdx from room state")
                                        player.setQueue(mediaItems, hostIdx, hostPos)
                                    } else {
                                        log.w("SYNC_QUEUE: host current track not in queue; defaulting to start")
                                        player.setQueue(mediaItems, 0, 0L)
                                    }
                                }
                            } finally {
                                connection.allowInternalSync = false
                            }

                            if (wasPlaying && !(player.playWhenReady && player.state.value == PlaybackState.READY)) {
                                connection.play()
                            }

                            try {
                                connection.setQueueTitle(queueTitle)
                            } catch (e: Exception) {
                                log.e("Failed to set queue title during SYNC_QUEUE", e)
                            }
                        }
                    }
                }
            } finally {
                // Minimal delay to prevent feedback loops
                scope.launch {
                    delay(200)
                    isSyncing = false
                }
            }
        }

        private fun handleSyncState(
            state: SyncStatePayload,
            forceFullState: Boolean = false,
        ) {
            if (state.revision > 0L && state.revision < lastAppliedRevision) {
                log.d("Ignoring stale sync revision ${state.revision} < $lastAppliedRevision")
                return
            }
            lastAppliedRevision = maxOf(lastAppliedRevision, state.revision)
            val currentTrack = state.currentTrackOrNull
            log.d("handleSyncState: playing=${state.isPlaying}, pos=${state.position}, track=${currentTrack?.id}")
            if (!forceFullState && currentTrack != null && bufferingTrackId == currentTrack.id) {
                pendingSyncState = state
                applyPendingSyncIfReady()
                applyHostVolumeIfNeeded(state.volume)
                return
            }
            val localTrackId = playerConnection?.currentMediaId
            if (!forceFullState && currentTrack != null && localTrackId == currentTrack.id && bufferingTrackId == null) {
                handlePlaybackSync(
                    PlaybackActionPayload(
                        action = if (state.isPlaying) PlaybackActions.PLAY else PlaybackActions.PAUSE,
                        trackId = currentTrack.id,
                        position = state.position,
                        serverTime = state.lastUpdate,
                        revision = state.revision,
                    ),
                )
                applyHostVolumeIfNeeded(state.volume)
                return
            }
            applyPlaybackState(
                currentTrack = currentTrack,
                isPlaying = state.isPlaying,
                position = state.position,
                queue = state.queue,
                effectiveAtServerTime = state.lastUpdate,
                bypassBuffer = true, // Manual sync: bypass buffer
            )
            applyHostVolumeIfNeeded(state.volume)
        }

        private fun applyPlaybackState(
            currentTrack: TrackInfo?,
            isPlaying: Boolean,
            position: Long,
            queue: List<TrackInfo>?,
            queueTitle: String? = null, // New param
            effectiveAtServerTime: Long? = null,
            bypassBuffer: Boolean = false,
        ) {
            invalidatePendingQueueMutations()
            val connection = playerConnection
            if (connection == null) {
                log.w("Cannot apply playback state - no player")
                return
            }
            val player = connection
            cancelDriftCorrection()
            val initialPosition = client.positionAtServerTime(position, effectiveAtServerTime, isPlaying)

            log.d("Applying playback state: track=${currentTrack?.id}, pos=$position, queue=${queue?.size}, bypassBuffer=$bypassBuffer")

            // Cancel any pending sync job
            activeSyncJob?.cancel()

            // If no track, just pause and clear/set queue
            if (currentTrack == null) {
                log.d("No track in state, pausing")
                val generation = ++currentTrackGeneration
                scope.launch(Dispatchers.Main) {
                    // Verify we're still on the same track generation (no newer track change arrived)
                    if (currentTrackGeneration != generation) {
                        log.d("Skipping stale track generation: $generation vs current $currentTrackGeneration")
                        return@launch
                    }

                    if (playerConnection !== connection) return@launch
                    isSyncing = true
                    connection.allowInternalSync = true
                    player.setShuffle(false)
                    if (queue != null && queue.isNotEmpty()) {
                        val mediaItems = queue.map { it.toMediaMetadata() }
                        player.setQueue(mediaItems, 0, 0L)
                    } else {
                        player.clearQueue()
                    }
                    connection.pause()
                    try {
                        connection.setQueueTitle(queueTitle)
                    } catch (e: Exception) {
                        log.e("Failed to set queue title for empty state", e)
                    }
                    connection.allowInternalSync = false
                    isSyncing = false
                }
                return
            }

            bufferingTrackId = currentTrack.id
            val generation = ++currentTrackGeneration

            scope.launch(Dispatchers.Main) {
                // Verify we're still on the same track generation (no newer track change arrived)
                if (currentTrackGeneration != generation) {
                    log.d("Skipping stale track generation: $generation vs current $currentTrackGeneration (track ${currentTrack.id})")
                    return@launch
                }

                if (playerConnection !== connection) return@launch
                isSyncing = true
                connection.allowInternalSync = true

                try {
                    player.setShuffle(false)
                    // Re-verify generation before applying media items (critical section)
                    if (currentTrackGeneration != generation) {
                        log.d("Stale generation detected before setMediaItems: $generation vs $currentTrackGeneration")
                        return@launch
                    }

                    // Apply queue/media (same)
                    val mediaItems =
                        canonicalPlaybackQueue(currentTrack, queue.orEmpty())
                            .map { it.toMediaMetadata() }
                    player.setQueue(mediaItems, 0, initialPosition)

                    connection.seekTo(initialPosition)

                    // Sync queue title
                    try {
                        connection.setQueueTitle(queueTitle ?: "Listen Together")
                    } catch (e: Exception) {
                        log.e("Failed to set queue title during applyPlaybackState", e)
                    }

                    if (bypassBuffer) {
                        // Manual sync/reconnect: apply play/pause immediately, no buffer protocol
                        log.d("Bypass buffer: immediately applying play=$isPlaying at pos=$position")

                        // Wait for player to be ready before seek/play
                        var attempts = 0
                        while (player.state.value != PlaybackState.READY && attempts < 100) {
                            delay(50)
                            attempts++
                        }
                        if (player.state.value == PlaybackState.READY) {
                            val readyPosition = client.positionAtServerTime(position, effectiveAtServerTime, isPlaying)
                            log.d("Player ready after ${attempts * 50}ms, seeking to $readyPosition")
                            connection.seekTo(readyPosition)
                            if (isPlaying) {
                                connection.play()
                                startDriftCorrection(connection, currentTrack.id, position, effectiveAtServerTime)
                                log.d("Bypass: PLAY issued")
                            } else {
                                connection.pause()
                                log.d("Bypass: PAUSE issued")
                            }
                        } else {
                            log.w("Player not ready after 5s timeout during bypass sync")
                        }

                        // Clear sync state
                        pendingSyncState = null
                        bufferingTrackId = null
                        bufferCompleteReceivedForTrack = null
                    } else {
                        // Normal sync: pause, store pending, send buffer_ready
                        connection.pause()
                        pendingSyncState =
                            SyncStatePayload(
                                currentTrack = currentTrack,
                                isPlaying = isPlaying,
                                position = position,
                                lastUpdate = effectiveAtServerTime ?: 0L,
                            )
                        applyPendingSyncIfReady()
                        client.sendBufferReady(currentTrack.id)
                    }
                } catch (e: Exception) {
                    log.e("Error applying playback state", e)
                } finally {
                    connection.allowInternalSync = false
                    delay(200)
                    isSyncing = false
                }
            }
        }

        private fun syncToTrack(
            track: TrackInfo,
            shouldPlay: Boolean,
            position: Long,
        ) {
            log.d("syncToTrack: ${track.title}, play: $shouldPlay, pos: $position")

            // Track which buffer-complete we expect for this load
            bufferingTrackId = track.id
            val generation = currentTrackGeneration

            activeSyncJob?.cancel()
            activeSyncJob =
                scope.launch(ioDispatcher) {
                    try {
                        // Check if a newer track change arrived - skip this load if stale
                        if (currentTrackGeneration != generation) {
                            log.d("Skipping stale syncToTrack for ${track.id} (generation $generation vs $currentTrackGeneration)")
                            isSyncing = false
                            return@launch
                        }

                        // Use YouTube API to play the track by ID
                        YouTube
                            .queue(listOf(track.id))
                            .onSuccess { queue ->
                                log.d("Got queue for track ${track.id}")
                                launch(Dispatchers.Main) {
                                    // Final generation check before applying changes
                                    if (currentTrackGeneration != generation) {
                                        log.d(
                                                "Skipping stale track application for ${track.id} (generation $generation vs $currentTrackGeneration)",
                                            )
                                        isSyncing = false
                                        return@launch
                                    }

                                    val connection =
                                        playerConnection ?: run {
                                            isSyncing = false
                                            return@launch
                                        }
                                    if (playerConnection !== connection) {
                                        isSyncing = false
                                        return@launch
                                    }
                                    isSyncing = true
                                    // Allow internal sync to bypass playback blocking for guests
                                    connection.allowInternalSync = true
                                    connection.playQueue(
                                        YouTubeQueue(
                                            endpoint = WatchEndpoint(videoId = track.id),
                                            preloadItem = queue.firstOrNull()?.toMediaMetadata(),
                                        ),
                                    )
                                    try {
                                        connection.setQueueTitle("Listen Together") // Set default title
                                    } catch (e: Exception) {
                                        log.e("Failed to set queue title", e)
                                    }
                                    connection.allowInternalSync = false

                                    // Wait for player to be ready - monitor actual player state
                                    var waitCount = 0
                                    while (waitCount < 40) { // Max 2 seconds (40 * 50ms)
                                        // Check generation again while waiting
                                        if (currentTrackGeneration != generation) {
                                            log.d("Generation changed while waiting for player ready - aborting sync for ${track.id}")
                                            isSyncing = false
                                            return@launch
                                        }
                                        try {
                                            val player = connection
                                            if (player.state.value == PlaybackState.READY) {
                                                log.d("Player ready after ${waitCount * 50}ms")
                                                break
                                            }
                                        } catch (e: Exception) {
                                            log.e("Error checking player state", e)
                                            break
                                        }
                                        delay(50)
                                        waitCount++
                                    }

                                    // Do NOT seek here; defer the exact seek until after the server signals buffer-complete
                                    // Ensure paused state before signaling ready
                                    connection.pause()

                                    // Store pending sync (guest will apply seek + play/pause after BufferComplete)
                                    pendingSyncState =
                                        SyncStatePayload(
                                            currentTrack = track,
                                            isPlaying = shouldPlay,
                                            position = position,
                                        lastUpdate = 0L,
                                        )

                                    // Apply immediately if buffer-complete already arrived
                                    applyPendingSyncIfReady()

                                    // Signal we're ready to play
                                    client.sendBufferReady(track.id)
                                    log.d("Sent buffer ready for ${track.id}, pending sync stored: pos=$position, play=$shouldPlay")

                                    // Minimal delay before accepting sync commands
                                    delay(100)
                                    isSyncing = false
                                }
                            }.onFailure { e ->
                                log.e("Failed to load track ${track.id}", e)
                                playerConnection?.allowInternalSync = false
                                isSyncing = false
                            }
                    } catch (e: Exception) {
                        log.e("Error syncing to track", e)
                        playerConnection?.allowInternalSync = false
                        isSyncing = false
                    }
                }
        }

        // Public API for host actions

        /**
         * Connect to the Listen Together server
         */
        fun connect() {
            log.d("Connecting to server")
            client.connect()
        }

        /**
         * Disconnect from the server
         */
        fun disconnect() {
            log.d("Disconnecting from server")
            cleanup()
            client.disconnect()
        }

        /**
         * Create a new room
         */
        fun createRoom(username: String) {
            log.d("Creating room with username: $username")
            client.createRoom(username)
        }

        /**
         * Join an existing room
         */
        fun joinRoom(
            roomCode: String,
            username: String,
        ) {
            log.d("Joining room $roomCode as $username")
            client.joinRoom(roomCode, username)
        }

        /**
         * Leave the current room
         */
        fun leaveRoom() {
            log.d("Leaving room")
            cleanup()
            client.leaveRoom()
        }

        /**
         * Approve a join request
         */
        fun approveJoin(userId: String) = client.approveJoin(userId)

        /**
         * Reject a join request
         */
        fun rejectJoin(
            userId: String,
            reason: String? = null,
        ) = client.rejectJoin(userId, reason)

        /**
         * Kick a user
         */
        fun kickUser(
            userId: String,
            reason: String? = null,
        ) = client.kickUser(userId, reason)

        /**
         * Block a user permanently (internal list)
         */
        fun blockUser(username: String) = client.blockUser(username)

        /**
         * Unblock a previously blocked user
         */
        fun unblockUser(username: String) = client.unblockUser(username)

        /**
         * Transfer host role to another user
         */
        fun transferHost(newHostId: String) = client.transferHost(newHostId)

        /**
         * Internal track change - bypasses isSyncing check for initial state sync
         */
        private fun sendTrackChangeInternal(metadata: MediaMetadata) {
            if (!isHost) return

            // Use a default duration of 3 minutes if duration is 0 or negative
            val durationMs = if (metadata.duration > 0) metadata.duration.toLong() * 1000 else 180000L

             val trackInfo =
                 TrackInfo(
                     id = metadata.id,
                     title = metadata.title,
                     artist = metadata.artists.joinToArtistString(artistSeparator()) { it.name },
                    album = metadata.album?.title,
                    duration = durationMs,
                    thumbnail = metadata.thumbnailUrl,
                    suggestedBy = metadata.suggestedBy,
                )

            log.d("Sending track change: ${trackInfo.title}, duration: $durationMs")

            // Also grab current queue to send along with track change
            val currentQueue =
                try {
                    playerConnection?.let { connection ->
                        upcomingQueueItems(connection.queue.value, connection.queueIndex.value)
                            .map { it.toTrackInfo() }
                    }
                } catch (e: Exception) {
                    log.e("Failed to get current queue", e)
                    null
                }
            val currentTitle =
                try {
                    playerConnection?.queueTitle?.value
                } catch (e: Exception) {
                    log.e("Failed to get current title", e)
                    null
                }

            client.sendPlaybackAction(
                PlaybackActions.CHANGE_TRACK,
                queueTitle = currentTitle,
                trackInfo = trackInfo,
                queue = currentQueue,
            )
        }

        private fun startQueueSyncObservation() {
            if (queueObserverJob?.isActive == true) return

            log.d("Starting queue sync observation")
            queueObserverJob =
                scope.launch {
                    playerConnection
                        ?.let { connection ->
                            combine(connection.queue, connection.queueIndex) { windows, currentIndex ->
                                upcomingQueueItems(windows, currentIndex).map { it.toTrackInfo() }
                            }
                        }?.distinctUntilChanged()
                        ?.collectLatest { tracks ->
                            if (!isHost || !isInRoom || isSyncing) return@collectLatest

                            delay(500) // Debounce rapid playlist manipulations

                            log.d("Sending SYNC_QUEUE with ${tracks.size} items")
                            val queueTitle =
                                try {
                                    playerConnection?.queueTitle?.value
                                } catch (e: Exception) {
                                    log.e("Failed to get queue title", e)
                                    null
                                }
                            client.sendPlaybackAction(
                                PlaybackActions.SYNC_QUEUE,
                                queueTitle = queueTitle,
                                queue = tracks,
                            )
                        }
                }
        }

        private fun startVolumeSyncObservation() {
            if (volumeObserverJob?.isActive == true) return

            log.d("Starting volume sync observation")
            volumeObserverJob =
                scope.launch {
                    playerConnection
                        ?.volume
                        ?.collectLatest { volume ->
                            sendHostVolume(reportedHostVolume ?: volume)
                        }
                }
        }

        /** The host's level when it is not the player's own, so that guests follow it instead. */
        fun reportHostVolume(volume: Float) {
            reportedHostVolume = volume
            sendHostVolume(volume)
        }

        private fun sendHostVolume(volume: Float) {
            if (!isHost || !isInRoom || !syncHostVolumeEnabled.value) return

            val normalized = volume.coerceIn(0f, 1f)
            val last = lastSyncedVolume
            if (last != null && kotlin.math.abs(last - normalized) < 0.01f) return

            lastSyncedVolume = normalized
            client.sendPlaybackAction(PlaybackActions.SET_VOLUME, volume = normalized)
        }

        private fun stopVolumeSyncObservation() {
            volumeObserverJob?.cancel()
            volumeObserverJob = null
            lastSyncedVolume = null
        }

        private fun QueueItem.toTrackInfo(): TrackInfo {
            val durationMs = if (metadata.duration > 0) metadata.duration.toLong() * 1000 else 180000L
            return TrackInfo(
                id = metadata.id,
                title = metadata.title,
                artist = metadata.artists.joinToArtistString(artistSeparator()) { it.name },
                album = metadata.album?.title,
                duration = durationMs,
                thumbnail = metadata.thumbnailUrl,
                suggestedBy = metadata.suggestedBy,
            )
        }

        private fun stopQueueSyncObservation() {
            queueObserverJob?.cancel()
            queueObserverJob = null
        }

        private fun TrackInfo.toMediaMetadata(): MediaMetadata =
            MediaMetadata(
                id = id,
                title = title,
                artists = listOf(Artist(id = "", name = artist)),
                album = album.takeIf(String::isNotEmpty)?.let { Album(id = "", title = it) },
                duration = (duration / 1000).toInt(),
                thumbnailUrl = thumbnail.takeIf(String::isNotEmpty),
                suggestedBy = suggestedBy.takeIf(String::isNotEmpty),
            )

        /**
         * Request sync state from server (for guests to re-sync)
         * Call this when a guest presses play/pause to sync with host
         */
        fun requestSync() {
            if (!isInRoom || isHost) {
                log.d("requestSync: not applicable (isInRoom=$isInRoom, isHost=$isHost)")
                return
            }
            log.d("Requesting sync from server")
            client.requestSync()
        }

        /**
         * Clear logs
         */
        fun clearLogs() = client.clearLogs()

        // Suggestions API

        /**
         * Suggest the given track to the host (guest only)
         */
        fun suggestTrack(track: TrackInfo) = client.suggestTrack(track)

        /**
         * Approve a suggestion (host only)
         */
        fun approveSuggestion(suggestionId: String) {
            if (!isHost) return
            // Send approval; server will insert-next and broadcast once
            client.approveSuggestion(suggestionId)
        }

        /**
         * Reject a suggestion (host only)
         */
        fun rejectSuggestion(
            suggestionId: String,
            reason: String? = null,
        ) = client.rejectSuggestion(suggestionId, reason)

        /**
         * Force reconnection to server (for manual recovery)
         */
        fun forceReconnect() {
            log.d("Forcing reconnection")
            client.forceReconnect()
        }

        /**
         * Get persisted room code if available
         */
        fun getPersistedRoomCode(): String? = client.getPersistedRoomCode()

        /**
         * Get current session age
         */
        fun getSessionAge(): Long = client.getSessionAge()

        // Heartbeat timer
        private var heartbeatJob: Job? = null

        private fun startHeartbeat() {
            if (heartbeatJob?.isActive == true) return
            heartbeatJob =
                scope.launch {
                    while (heartbeatJob?.isActive == true && isInRoom && isHost) {
                        delay(8000L)
                        playerConnection?.let { player ->
                            if (player.playWhenReady && player.state.value == PlaybackState.READY) {
                                val pos = player.positionMs
                                val beatTrackId = player.currentMediaId
                                log.d("Host heartbeat: sending PLAY at pos $pos track=$beatTrackId")
                                client.sendPlaybackAction(
                                    PlaybackActions.PLAY,
                                    trackId = beatTrackId,
                                    position = pos,
                                )
                            }
                        }
                    }
                }
            log.d("Host heartbeat started (8s interval)")
        }

        private fun stopHeartbeat() {
            heartbeatJob?.cancel()
            heartbeatJob = null
            log.d("Host heartbeat stopped")
        }
    }
