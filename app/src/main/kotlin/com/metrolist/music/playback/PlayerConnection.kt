/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM
import androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM
import androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
import androidx.media3.common.Player.REPEAT_MODE_OFF
import androidx.media3.common.Player.STATE_ENDED
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import com.metrolist.music.models.youTubeId
import com.metrolist.music.connect.RemoteConnectPlayer
import com.metrolist.music.constants.SleepTimerCustomDaysKey
import com.metrolist.music.constants.SleepTimerDayTimesKey
import com.metrolist.music.constants.SleepTimerDefaultKey
import com.metrolist.music.constants.SleepTimerEnabledKey
import com.metrolist.music.constants.SleepTimerEndTimeKey
import com.metrolist.music.constants.SleepTimerRepeatKey
import com.metrolist.music.constants.SleepTimerStartTimeKey
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.Song
import com.metrolist.music.extensions.currentMetadata
import com.metrolist.music.extensions.getCurrentQueueIndex
import com.metrolist.music.extensions.getQueueWindows
import com.metrolist.music.extensions.metadata
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.extensions.togglePlayPause
import com.metrolist.music.extensions.withUpdatedMetadata
import com.metrolist.music.playback.queues.isUserQueued
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.playback.MusicService.MusicBinder
import com.metrolist.music.playback.queues.Queue
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.get
import com.metrolist.music.utils.reportException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import timber.log.Timber
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.roundToInt

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerConnection(
    context: Context,
    binder: MusicBinder,
    val database: MusicDatabase,
    scope: CoroutineScope,
) : Player.Listener,
    PlayerController {
    private companion object {
        private const val TAG = "PlayerConnection"
    }

    val service = binder.service
    private val playerReadinessFlow = service.isPlayerReady

    private fun getPlayerSafe(): ExoPlayer {
        check(playerReadinessFlow.value) {
            "Player not yet initialized in MusicService; " +
                "service.isPlayerReady=${playerReadinessFlow.value}"
        }
        return try {
            service.player
        } catch (e: UninitializedPropertyAccessException) {
            throw IllegalStateException(
                "MusicService.player field not initialized despite isPlayerReady=true; " +
                    "possible race condition in service startup",
                e,
            )
        }
    }

    private fun getPlayerOrNull(): ExoPlayer? =
        try {
            if (!playerReadinessFlow.value) return null
            service.player
        } catch (_: UninitializedPropertyAccessException) {
            null
        } catch (_: NullPointerException) {
            null
        }

    /** The local player, or the stand-in for the Connect device this device controls. */
    val player: Player
        get() = service.remotePlayer.value ?: getPlayerSafe()

    /** Tracks whether player initialization completed successfully */
    private val isPlayerInitialized = MutableStateFlow(service.isPlayerReady.value)

    val playbackState: MutableStateFlow<Int>
    private val playWhenReadyFlow: MutableStateFlow<Boolean>
    override val isPlaying: kotlinx.coroutines.flow.StateFlow<Boolean>

    private val initialState: Triple<Int, Boolean, Boolean> =
        try {
            val initialPlayer = getPlayerOrNull()
            if (initialPlayer != null) {
                Triple(
                    initialPlayer.playbackState,
                    initialPlayer.playWhenReady,
                    initialPlayer.playWhenReady && initialPlayer.playbackState != STATE_ENDED,
                )
            } else {
                Timber.tag(TAG).w("Player not ready during construction; using safe defaults")
                Triple(Player.STATE_IDLE, false, false)
            }
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error during PlayerConnection initialization, using defaults")
            Triple(Player.STATE_IDLE, false, false)
        }

    init {
        Timber.tag(TAG).d("PlayerConnection init: playerReady=${playerReadinessFlow.value}")

        playbackState = MutableStateFlow(initialState.first)
        playWhenReadyFlow = MutableStateFlow(initialState.second)
        isPlaying =
            combine(playbackState, playWhenReadyFlow) { state, ready ->
                ready && state != STATE_ENDED
            }.stateIn(
                scope,
                SharingStarted.Lazily,
                initialState.third,
            )

        // Track service readiness changes in background.
        scope.launch {
            playerReadinessFlow.collect { ready ->
                isPlayerInitialized.value = ready
                if (ready) {
                    Timber.tag(TAG).d("Service player initialization detected by PlayerConnection")
                }
            }
        }

        Timber.tag(TAG).d("PlayerConnection state flows initialized successfully")
    }

    override val isEffectivelyPlaying =
        combine(
            isPlaying,
            service.castConnectionHandler?.isCasting ?: MutableStateFlow(false),
            service.castConnectionHandler?.castIsPlaying ?: MutableStateFlow(false),
        ) { localPlaying, isCasting, castPlaying ->
            if (isCasting) castPlaying else localPlaying
        }.stateIn(
            scope,
            SharingStarted.Lazily,
            initialState.third,
        )

    override val mediaMetadata = MutableStateFlow(getPlayerOrNull()?.currentMetadata)
    // stateIn so the latest DB result is cached and shared: on resume / re-subscription the value
    // is available immediately instead of re-running the Room query (which delayed now-playing
    // details, format and like-state on every foreground). Lazily keeps it hot across lifecycle
    // pauses, matching isPlaying above. StateFlow is still a Flow, so existing collectors are unaffected.
    override val currentSong =
        mediaMetadata.flatMapLatest {
            database.song(it?.id)
        }.stateIn(scope, SharingStarted.Lazily, null)
    override val currentLyrics =
        mediaMetadata.flatMapLatest { mediaMetadata ->
            database.lyrics(mediaMetadata?.id)
        }.stateIn(scope, SharingStarted.Lazily, null)
    override val currentFormat =
        mediaMetadata.flatMapLatest { mediaMetadata ->
            database.format(mediaMetadata?.id?.let(::youTubeId))
        }.stateIn(scope, SharingStarted.Lazily, null)

    override val queueTitle = MutableStateFlow<String?>(null)
    val queueWindows = MutableStateFlow<List<Timeline.Window>>(emptyList())
    override val currentMediaItemIndex = MutableStateFlow(-1)
    val currentWindowIndex = MutableStateFlow(-1)

    /** Number of user-queued songs following the current one in [queueWindows]. */
    override val userQueueSize = MutableStateFlow(0)

    override val shuffleModeEnabled = MutableStateFlow(false)
    val repeatMode = MutableStateFlow(REPEAT_MODE_OFF)

    override val canSkipPrevious = MutableStateFlow(true)
    override val canSkipNext = MutableStateFlow(true)

    val error = MutableStateFlow<PlaybackException?>(null)
    override val isMuted = service.isMuted
    override val currentStreamClient = service.currentStreamClient

    override val waitingForNetworkConnection = service.waitingForNetworkConnection

    // Eagerly, so that reading .value is right even while nothing collects these.
    override val state =
        playbackState.map(::toPlaybackState).stateIn(scope, SharingStarted.Eagerly, toPlaybackState(playbackState.value))
    override val repeat =
        repeatMode.map(::toRepeatMode).stateIn(scope, SharingStarted.Eagerly, toRepeatMode(repeatMode.value))
    override val playbackError =
        error.map(::toPlaybackError).stateIn(scope, SharingStarted.Eagerly, toPlaybackError(error.value))
    override val queue = MutableStateFlow<List<QueueItem>>(emptyList())
    override val queueIndex = MutableStateFlow(-1)
    override val volume: StateFlow<Float>
        get() = service.playerVolume

    private val eventFlow =
        MutableSharedFlow<PlayerEvent>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val events: Flow<PlayerEvent> = eventFlow

    override val currentMediaId: String?
        get() = player.currentMediaItem?.mediaId
    override val positionMs: Long
        get() = player.currentPosition
    override val durationMs: Long?
        get() = player.duration.takeIf { it != C.TIME_UNSET }
    override var playWhenReady: Boolean
        get() = player.playWhenReady
        set(value) {
            player.playWhenReady = value
        }
    override val speed: Float
        get() = player.playbackParameters.speed
    override val pitch: Float
        get() = player.playbackParameters.pitch
    override val itemCount: Int
        get() = player.mediaItemCount

    // Callback to check if playback changes should be blocked (e.g., Listen Together guest)
    override var shouldBlockPlaybackChanges: (() -> Boolean)? = null

    // Flag to allow internal sync operations to bypass blocking (set by ListenTogetherManager)
    @Volatile
    override var allowInternalSync: Boolean = false

    override var onSkipPrevious: (() -> Unit)? = null
    override var onSkipNext: (() -> Unit)? = null

    private var attachedPlayer: Player? = null

    init {
        scope.launch {
            combine(service.playerFlow, service.remotePlayer) { local, remote -> remote ?: local }.collect { newPlayer ->
                if (newPlayer != null && newPlayer != attachedPlayer) {
                    updateAttachedPlayer(newPlayer)
                }
            }
        }
        val readyPlayer = getPlayerOrNull()
        if (attachedPlayer == null && readyPlayer != null) {
            updateAttachedPlayer(readyPlayer)
        }
        scope.launch {
            service.userQueueVersion.collect {
                attachedPlayer?.let(::refreshQueue)
            }
        }

        Timber.tag(TAG).d("PlayerConnection flow observer registered; playerReady=${playerReadinessFlow.value}")
    }

    private fun updateAttachedPlayer(newPlayer: Player) {
        attachedPlayer?.removeListener(this)
        attachedPlayer = newPlayer
        newPlayer.addListener(this)
        // Refresh all state from new player
        playbackState.value = newPlayer.playbackState
        playWhenReadyFlow.value = newPlayer.playWhenReady
        mediaMetadata.value = newPlayer.currentMetadata
        queueTitle.value = shownQueueTitle()
        refreshQueue(newPlayer)
        currentMediaItemIndex.value = newPlayer.currentMediaItemIndex
        shuffleModeEnabled.value = newPlayer.shuffleModeEnabled
        repeatMode.value = newPlayer.repeatMode
        Timber.tag(TAG).d("Attached to new player instance: $newPlayer")
    }

    private fun refreshQueue(player: Player) {
        val windows = player.getQueueWindows()
        val currentIndex = player.getCurrentQueueIndex()
        queueWindows.value = windows
        currentWindowIndex.value = currentIndex
        queue.value =
            windows.mapNotNull { window ->
                window.mediaItem.metadata?.let { QueueItem(window.uid, it, window.mediaItem.isUserQueued) }
            }
        updateQueueIndex()
        userQueueSize.value =
            if (currentIndex < 0) {
                0
            } else {
                windows.drop(currentIndex + 1).takeWhile { it.mediaItem.isUserQueued }.size
            }
    }

    // A window without metadata is not in [queue], so the index is looked up rather than copied.
    private fun updateQueueIndex() {
        val uid = queueWindows.value.getOrNull(currentWindowIndex.value)?.uid
        queueIndex.value = if (uid == null) -1 else queue.value.indexOfFirst { it.uid == uid }
    }

    override fun playQueue(queue: Queue) {
        // Block if Listen Together guest (unless internal sync)
        if (!allowInternalSync && shouldBlockPlaybackChanges?.invoke() == true) {
            Timber.tag("PlayerConnection").d("playQueue blocked - Listen Together guest")
            return
        }
        if (!playerReadinessFlow.value) {
            Timber.tag(TAG).w("playQueue called before player ready; delegating to service")
        }
        try {
            service.playQueue(queue)
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in playQueue")
            throw e
        }
    }

    override fun refreshSongMetadata(song: Song) {
        val player = getPlayerOrNull() ?: return
        val updatedMetadata = song.toMediaMetadata()
        repeat(player.mediaItemCount) { index ->
            val mediaItem = player.getMediaItemAt(index)
            if (mediaItem.mediaId == song.id) {
                player.replaceMediaItem(index, mediaItem.withUpdatedMetadata(updatedMetadata))
            }
        }
        mediaMetadata.value = player.currentMetadata
    }

    override fun startRadioSeamlessly() {
        // Block if Listen Together guest
        if (shouldBlockPlaybackChanges?.invoke() == true) {
            Timber.tag("PlayerConnection").d("startRadioSeamlessly blocked - Listen Together guest")
            return
        }
        if (!playerReadinessFlow.value) {
            Timber.tag(TAG).w("startRadioSeamlessly called before player ready; delegating to service")
        }
        try {
            service.startRadioSeamlessly()
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in startRadioSeamlessly")
            throw e
        }
    }

    fun playNext(item: MediaItem) = playNext(listOf(item))

    override fun playNext(items: List<MediaMetadata>) = playNext(items.map { it.toMediaItem() })

    @JvmName("playNextMediaItems")
    fun playNext(items: List<MediaItem>) {
        // Block if Listen Together guest (unless internal sync)
        if (!allowInternalSync && shouldBlockPlaybackChanges?.invoke() == true) {
            Timber.tag("PlayerConnection").d("playNext blocked - Listen Together guest")
            return
        }
        try {
            service.playNext(items)
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in playNext")
            throw e
        }
    }

    fun addToQueue(item: MediaItem) = addToQueue(listOf(item))

    override fun addToQueue(items: List<MediaMetadata>) = addToQueue(items.map { it.toMediaItem() })

    @JvmName("addToQueueMediaItems")
    fun addToQueue(items: List<MediaItem>) {
        // Block if Listen Together guest (unless internal sync)
        if (!allowInternalSync && shouldBlockPlaybackChanges?.invoke() == true) {
            Timber.tag("PlayerConnection").d("addToQueue blocked - Listen Together guest")
            return
        }
        try {
            service.addToQueue(items)
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in addToQueue")
            throw e
        }
    }

    private fun canEditQueue(action: String): Boolean {
        if (!allowInternalSync && shouldBlockPlaybackChanges?.invoke() == true) {
            Timber.tag(TAG).d("$action blocked - Listen Together guest")
            return false
        }
        return true
    }

    override fun clearUserQueue() {
        if (canEditQueue("clearUserQueue")) service.clearUserQueue()
    }

    override fun skipToQueueItem(index: Int) {
        if (canEditQueue("skipToQueueItem")) service.skipToQueueItem(index)
    }

    override fun moveQueueItem(
        from: Int,
        to: Int,
        toUserQueue: Boolean,
    ) {
        moveQueueItems(from, 1, to, toUserQueue)
    }

    fun moveQueueItems(
        from: Int,
        count: Int,
        to: Int,
        toUserQueue: Boolean,
    ) {
        if (canEditQueue("moveQueueItem")) service.moveQueueItem(from, to, toUserQueue, count)
    }

    fun restoreQueueItem(
        index: Int,
        item: MediaItem,
    ) {
        if (canEditQueue("restoreQueueItem")) service.restoreQueueItem(index, item)
    }

    override fun restoreQueueItem(
        index: Int,
        item: MediaMetadata,
    ) = restoreQueueItem(index, item.toMediaItem())

    override fun itemAt(index: Int): MediaMetadata? =
        player.takeIf { index in 0 until it.mediaItemCount }?.getMediaItemAt(index)?.metadata

    override fun setQueue(
        items: List<MediaMetadata>,
        startIndex: Int,
        positionMs: Long,
    ) = player.setMediaItems(items.map { it.toMediaItem() }, startIndex, positionMs)

    override fun insertItems(
        index: Int,
        items: List<MediaMetadata>,
    ) = player.addMediaItems(index, items.map { it.toMediaItem() })

    override fun removeItems(
        fromIndex: Int,
        toIndex: Int,
    ) = player.removeMediaItems(fromIndex, toIndex)

    override fun clearQueue() = player.clearMediaItems()

    // [queueTitle] picks it up at the next timeline change.
    override fun setQueueTitle(title: String?) {
        service.queueTitle = title
    }

    override fun stop() = player.stop()

    override fun setShuffle(enabled: Boolean) {
        player.shuffleModeEnabled = enabled
    }

    override fun setRepeatMode(mode: RepeatMode) {
        player.repeatMode =
            when (mode) {
                RepeatMode.OFF -> REPEAT_MODE_OFF
                RepeatMode.ALL -> Player.REPEAT_MODE_ALL
                RepeatMode.ONE -> Player.REPEAT_MODE_ONE
            }
    }

    override fun setPlaybackSpeed(
        speed: Float,
        pitch: Float,
    ) {
        player.playbackParameters = PlaybackParameters(speed, pitch)
    }

    override fun setVolume(volume: Float) {
        service.playerVolume.value = volume
    }

    override fun toggleLike() {
        try {
            service.toggleLike()
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in toggleLike")
        }
    }

    override fun toggleMute() {
        service.toggleMute()
    }

    override fun setMuted(muted: Boolean) {
        service.setMuted(muted)
    }

    override fun toggleLibrary() {
        try {
            service.toggleLibrary()
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in toggleLibrary")
        }
    }

    /**
     * Toggle play/pause - handles Cast when active
     */
    override fun togglePlayPause() {
        if (!allowInternalSync && shouldBlockPlaybackChanges?.invoke() == true) return
        try {
            val castHandler = service.castConnectionHandler
            if (castHandler?.isCasting?.value == true) {
                if (castHandler.castIsPlaying.value) {
                    castHandler.pause()
                } else {
                    castHandler.play()
                }
            } else {
                player.togglePlayPause()
            }
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in togglePlayPause")
        }
    }

    /**
     * Start playback - handles Cast when active
     */
    override fun play() {
        try {
            val castHandler = service.castConnectionHandler
            if (castHandler?.isCasting?.value == true) {
                castHandler.play()
            } else {
                if (player.playbackState == Player.STATE_IDLE) {
                    player.prepare()
                }
                player.playWhenReady = true
            }
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in play")
        }
    }

    /**
     * Pause playback - handles Cast when active
     */
    override fun pause() {
        try {
            val castHandler = service.castConnectionHandler
            if (castHandler?.isCasting?.value == true) {
                castHandler.pause()
            } else {
                player.playWhenReady = false
            }
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in pause")
        }
    }

    /**
     * Seek to position - handles Cast when active
     */
    override fun seekTo(position: Long) {
        try {
            val castHandler = service.castConnectionHandler
            if (castHandler?.isCasting?.value == true) {
                castHandler.seekTo(position)
            } else {
                player.seekTo(position)
            }
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in seekTo")
        }
    }

    override fun seekToNext() {
        try {
            // When casting, use Cast skip instead of local player
            val castHandler = service.castConnectionHandler
            if (castHandler?.isCasting?.value == true) {
                castHandler.skipToNext()
                return
            }
            service.remotePlayer.value?.let { return it.seekToNext() }
            player.seekToNext()
            if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) {
                player.prepare()
            }
            player.playWhenReady = true
            onSkipNext?.invoke()
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in seekToNext")
        }
    }

    override var onRestartSong: (() -> Unit)? = null

    override fun seekToPrevious() {
        try {
            // When casting, use Cast skip instead of local player
            val castHandler = service.castConnectionHandler
            if (castHandler?.isCasting?.value == true) {
                castHandler.skipToPrevious()
                return
            }
            // The device keeps its own history, so it decides between restarting and going back.
            service.remotePlayer.value?.let { return it.seekToPrevious() }

            // Logic to mimic standard seekToPrevious behavior but with explicit callbacks
            // If we are more than 3 seconds in, just restart the song
            if (player.currentPosition > 3000 || !player.hasPreviousMediaItem()) {
                player.seekTo(0)
                if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) {
                    player.prepare()
                }
                player.playWhenReady = true
                onRestartSong?.invoke()
            } else {
                // Otherwise go to previous media item
                player.seekToPreviousMediaItem()
                if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) {
                    player.prepare()
                }
                player.playWhenReady = true
                onSkipPrevious?.invoke()
            }
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in seekToPrevious")
        }
    }

    private fun checkAndStartAutomaticSleepTimer(): Boolean {
        return try {
            val sleepTimerEnabled = service.applicationContext.dataStore.get(SleepTimerEnabledKey) ?: false
            Timber.tag(TAG).d("✓ Sleep Timer Check: enabled=$sleepTimerEnabled")

            if (!sleepTimerEnabled) {
                Timber.tag(TAG).d("✗ Sleep Timer disabled - skipping")
                return false
            }

            if (service.sleepTimer?.isActive == true) {
                Timber.tag(TAG).d("✗ Sleep Timer already active - skipping")
                return false
            }

            val sleepTimerRepeat = service.applicationContext.dataStore.get(SleepTimerRepeatKey) ?: "daily"
            val sleepTimerStartTime = service.applicationContext.dataStore.get(SleepTimerStartTimeKey) ?: "09:00"
            val sleepTimerEndTime = service.applicationContext.dataStore.get(SleepTimerEndTimeKey) ?: "23:00"
            val sleepTimerDefaultMinutes = (service.applicationContext.dataStore.get(SleepTimerDefaultKey) ?: 30f).roundToInt()
            val sleepTimerCustomDaysStr = service.applicationContext.dataStore.get(SleepTimerCustomDaysKey) ?: "0,1,2,3,4"
            val sleepTimerDayTimesStr = service.applicationContext.dataStore.get(SleepTimerDayTimesKey) ?: ""

            Timber
                .tag(
                    TAG,
                ).d(
                    "Sleep Timer Config: repeat=$sleepTimerRepeat start=$sleepTimerStartTime end=$sleepTimerEndTime default=$sleepTimerDefaultMinutes custom=$sleepTimerCustomDaysStr",
                )

            val currentTime = LocalTime.now()
            val adjustedDayOfWeek = LocalDate.now().dayOfWeek.value - 1

            Timber.tag(TAG).d("Current: time=$currentTime dayOfWeek=$adjustedDayOfWeek")

            val minutes =
                shouldAutoStartSleepTimer(
                    AutoSleepTimerSettings(
                        repeat = sleepTimerRepeat,
                        startTime = sleepTimerStartTime,
                        endTime = sleepTimerEndTime,
                        defaultMinutes = sleepTimerDefaultMinutes,
                        customDays = sleepTimerCustomDaysStr,
                        dayTimes = sleepTimerDayTimesStr,
                    ),
                    nowNanoOfDay = currentTime.toNanoOfDay(),
                    dayIndex = adjustedDayOfWeek,
                )

            if (minutes != null) {
                Timber.tag(TAG).i("AUTO SLEEP TIMER STARTED: $minutes minutes")
                service.sleepTimer?.start(minutes)
                return true
            }

            Timber.tag(TAG).d("✗ Day or time not in range")
            return false
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Sleep Timer error")
            return false
        }
    }

    override fun onPlaybackStateChanged(state: Int) {
        playbackState.value = state
        error.value = player.playerError
        eventFlow.tryEmit(PlayerEvent.PlaybackStateChanged(toPlaybackState(state)))
    }

    override fun onPlayWhenReadyChanged(
        newPlayWhenReady: Boolean,
        reason: Int,
    ) {
        val wasPlaying = playWhenReadyFlow.value
        playWhenReadyFlow.value = newPlayWhenReady

        // Central sleep timer trigger: fires on every paused -> playing transition,
        if (newPlayWhenReady && !wasPlaying) {
            checkAndStartAutomaticSleepTimer()
        }
        eventFlow.tryEmit(PlayerEvent.PlayWhenReadyChanged(newPlayWhenReady))
    }

    override fun onMediaItemTransition(
        mediaItem: MediaItem?,
        reason: Int,
    ) {
        mediaMetadata.value = mediaItem?.metadata
        currentMediaItemIndex.value = player.currentMediaItemIndex
        currentWindowIndex.value = player.getCurrentQueueIndex()
        updateQueueIndex()
        updateCanSkipPreviousAndNext()
        eventFlow.tryEmit(PlayerEvent.MediaItemTransition(mediaItem?.metadata, toTransitionReason(reason)))
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
            eventFlow.tryEmit(PlayerEvent.Seek(newPosition.positionMs))
        }
    }

    override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
        eventFlow.tryEmit(PlayerEvent.PlaybackParametersChanged(playbackParameters.speed, playbackParameters.pitch))
    }

    override fun onPlaylistMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) {
        queueTitle.value = shownQueueTitle()
    }

    /** The controlled device's queue source while one is controlled, else this device's. */
    private fun shownQueueTitle(): String? =
        if (attachedPlayer is RemoteConnectPlayer) attachedPlayer?.playlistMetadata?.title?.toString() else service.queueTitle

    override fun onTimelineChanged(
        timeline: Timeline,
        reason: Int,
    ) {
        refreshQueue(player)
        queueTitle.value = shownQueueTitle()
        currentMediaItemIndex.value = player.currentMediaItemIndex
        updateCanSkipPreviousAndNext()
        eventFlow.tryEmit(PlayerEvent.TimelineChanged)
    }

    override fun onShuffleModeEnabledChanged(enabled: Boolean) {
        shuffleModeEnabled.value = enabled
        refreshQueue(player)
        updateCanSkipPreviousAndNext()
    }

    override fun onRepeatModeChanged(mode: Int) {
        if (mode != player.repeatMode) return
        repeatMode.value = mode
        updateCanSkipPreviousAndNext()
    }

    override fun onPlayerErrorChanged(playbackError: PlaybackException?) {
        if (playbackError != null) {
            reportException(playbackError)
        }
        error.value = playbackError
    }

    private fun updateCanSkipPreviousAndNext() {
        if (!player.currentTimeline.isEmpty) {
            val window =
                player.currentTimeline.getWindow(player.currentMediaItemIndex, Timeline.Window())
            canSkipPrevious.value = player.isCommandAvailable(COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) ||
                !window.isLive ||
                player.isCommandAvailable(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            canSkipNext.value = window.isLive &&
                window.isDynamic ||
                player.isCommandAvailable(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
        } else {
            canSkipPrevious.value = false
            canSkipNext.value = false
        }
    }

    private fun toPlaybackState(state: Int): PlaybackState =
        when (state) {
            Player.STATE_BUFFERING -> PlaybackState.BUFFERING
            Player.STATE_READY -> PlaybackState.READY
            STATE_ENDED -> PlaybackState.ENDED
            else -> PlaybackState.IDLE
        }

    private fun toRepeatMode(mode: Int): RepeatMode =
        when (mode) {
            Player.REPEAT_MODE_ALL -> RepeatMode.ALL
            Player.REPEAT_MODE_ONE -> RepeatMode.ONE
            else -> RepeatMode.OFF
        }

    private fun toPlaybackError(error: PlaybackException?): PlaybackError? =
        error?.let { PlaybackError(it.errorCode, it.message) }

    private fun toTransitionReason(reason: Int): TransitionReason =
        when (reason) {
            Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> TransitionReason.REPEAT
            Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> TransitionReason.AUTO
            Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> TransitionReason.SEEK
            else -> TransitionReason.PLAYLIST_CHANGED
        }

    override fun dispose() {
        try {
            attachedPlayer?.removeListener(this)
            attachedPlayer = null
            Timber.tag(TAG).d("PlayerConnection disposed successfully")
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error during PlayerConnection disposal")
        }
    }
}
