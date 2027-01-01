package com.metrolist.music.playback

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import co.touchlab.kermit.Logger
import com.metrolist.extraction.InnerTubeXPlayer
import com.metrolist.innertubex.extraction.AudioQuality as InnerTubeXAudioQuality
import com.metrolist.innertubex.extraction.PoTokenResult
import com.metrolist.innertubex.extraction.TokenProvider
import com.metrolist.innertubex.extraction.generateClientPlaybackNonce
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.music.connect.ConnectPlayback
import com.metrolist.lastfm.LastFM
import com.metrolist.music.constants.AudioNormalizationKey
import com.metrolist.music.constants.AudioQuality
import com.metrolist.music.constants.AudioQualityKey
import com.metrolist.music.constants.AutoSkipNextOnErrorKey
import com.metrolist.music.constants.AutoplayKey
import com.metrolist.music.constants.CrossfadeDurationKey
import com.metrolist.music.constants.CrossfadeEnabledKey
import com.metrolist.music.constants.CrossfadeGaplessKey
import com.metrolist.music.constants.DisableLoadMoreWhenRepeatAllKey
import com.metrolist.music.constants.DynamicBackgroundBeatKey
import com.metrolist.music.constants.EnableLastFMScrobblingKey
import com.metrolist.music.constants.EnableSongCacheKey
import com.metrolist.music.constants.HideExplicitKey
import com.metrolist.music.constants.HideVideoSongsKey
import com.metrolist.music.constants.HistoryDuration
import com.metrolist.music.constants.LastFMUseNowPlaying
import com.metrolist.music.constants.LoudnessLevel
import com.metrolist.music.constants.LoudnessLevelKey
import com.metrolist.music.constants.MaxSongCacheSizeKey
import com.metrolist.music.constants.PauseListenHistoryKey
import com.metrolist.music.constants.PersistentQueueKey
import com.metrolist.music.constants.PersistentShuffleAcrossQueuesKey
import com.metrolist.music.constants.PlayerBackgroundStyle
import com.metrolist.music.constants.PlayerBackgroundStyleKey
import com.metrolist.music.constants.RememberShuffleAndRepeatKey
import com.metrolist.music.constants.RepeatModeKey
import com.metrolist.music.constants.ScrobbleDelayPercentKey
import com.metrolist.music.constants.ScrobbleDelaySecondsKey
import com.metrolist.music.constants.ScrobbleMinSongDurationKey
import com.metrolist.music.constants.ShuffleModeKey
import com.metrolist.music.constants.toInnerTubeX
import com.metrolist.music.constants.SleepTimerCustomDaysKey
import com.metrolist.music.constants.SleepTimerDayTimesKey
import com.metrolist.music.constants.SleepTimerDefaultKey
import com.metrolist.music.constants.SleepTimerEnabledKey
import com.metrolist.music.constants.SleepTimerEndTimeKey
import com.metrolist.music.constants.SleepTimerRepeatKey
import com.metrolist.music.constants.SleepTimerStartTimeKey
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.ioDispatcher
import com.metrolist.music.core.nowLocalDateTime
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.Event
import com.metrolist.music.eq.IosEqualizer
import com.metrolist.music.extensions.toEnum
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.isSongInVideo
import com.metrolist.music.models.youTubeId
import com.metrolist.music.models.PersistPlayerState
import com.metrolist.music.models.PersistQueue
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.playback.queues.Queue
import com.metrolist.music.playback.queues.YouTubeQueue
import com.metrolist.music.playback.queues.filterExplicit
import com.metrolist.music.playback.queues.filterVideoSongs
import com.metrolist.music.ui.utils.resize
import com.metrolist.music.utils.NetworkConnectivityObserver
import com.metrolist.music.utils.ScrobbleManager
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.higherResThumbnailCandidates
import com.metrolist.music.utils.safeDataStoreEdit
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionOptionKey
import platform.AVFAudio.AVAudioSessionInterruptionOptionShouldResume
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeEnded
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.setActive
import platform.AVFoundation.AVAsset
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemFailedToPlayToEndTimeErrorKey
import platform.AVFoundation.AVPlayerItemFailedToPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVPlayerItemStatusReadyToPlay
import platform.AVFoundation.AVPlayerItemStatusUnknown
import platform.AVFoundation.AVPlayerRateDidChangeNotification
import platform.AVFoundation.AVPlayerActionAtItemEndPause
import platform.AVFoundation.actionAtItemEnd
import platform.AVFoundation.AVQueuePlayer
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.addPeriodicTimeObserverForInterval
import platform.AVFoundation.asset
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.AVFoundation.duration
import platform.AVFoundation.muted
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.rate
import platform.AVFoundation.replaceCurrentItemWithPlayerItem
import platform.AVFoundation.seekToTime
import platform.AVFoundation.volume
import platform.CoreGraphics.CGImageCreateWithImageInRect
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreMedia.CMTime
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarUnitHour
import platform.Foundation.NSCalendarUnitMinute
import platform.Foundation.NSCalendarUnitSecond
import platform.Foundation.NSCalendarUnitWeekday
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.dataTaskWithURL
import platform.MediaPlayer.MPChangePlaybackPositionCommandEvent
import platform.MediaPlayer.MPMediaItemArtwork
import platform.MediaPlayer.MPMediaItemPropertyAlbumTitle
import platform.MediaPlayer.MPMediaItemPropertyArtwork
import platform.MediaPlayer.MPMediaItemPropertyArtist
import platform.MediaPlayer.MPMediaItemPropertyPlaybackDuration
import platform.MediaPlayer.MPMediaItemPropertyTitle
import platform.MediaPlayer.MPNowPlayingInfoCenter
import platform.MediaPlayer.MPNowPlayingInfoPropertyElapsedPlaybackTime
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackRate
import platform.MediaPlayer.MPRemoteCommandCenter
import platform.MediaPlayer.MPRemoteCommandHandlerStatusCommandFailed
import platform.MediaPlayer.MPRemoteCommandHandlerStatusSuccess
import platform.UIKit.UIImage
import platform.darwin.dispatch_get_main_queue

/**
 * The iOS player: an AVQueuePlayer fed with stream URLs resolved on demand.
 *
 * Streams Opus rewrapped into CAF by [IosOpusStream] where it can, else AAC (AudioQuality.MP4), as AVPlayer
 * cannot open WebM. One item is loaded at a time (no gapless preload), except with crossfade on: then a
 * second player opens the next track shortly before the end and the two swap roles as they overlap.
 *
 * The queue is saved to [IosQueueStore] and comes back paused on the next launch, unless the persistent
 * queue setting is off. [IosPlayerController] presents this player as the shared [PlayerController].
 *
 * A played track leaves what Android leaves: play time and a history event in the library, and an
 * entry in the account's watch history.
 */
private const val FADE_STEPS = 10

/** The waits between further asks for the audio session before playback gives up on it. */
private val SESSION_RETRY_MILLIS = listOf(250L, 500L, 1_000L, 2_000L)
private const val FADE_STEP_MILLIS = 25L
private const val POSITION_SAVE_INTERVAL_MILLIS = 10_000L
private const val CROSSFADE_STEP_MILLIS = 50L

/** Tracks that may die mid-play in a row before the skips stop: autoplay grows the queue with every skip. */
private const val MAX_MID_PLAY_FAILURES = 5

/** How long before the crossfade the next track is opened, so that it has buffered when it must sound. */
private const val CROSSFADE_PREPARE_SECONDS = 10.0

/** With less than this left of a track, a next track that only now became ready starts the plain way. */
private const val CROSSFADE_MIN_SECONDS = 1.0

/** A song inside a video that starts this close to where the last one ended plays on without a seek. */
private const val RUNS_ON_SECONDS = 1.5

/** How long before its end a song inside a video is watched closely: over a tick of the position. */
private const val SONG_END_SECONDS = 0.7

/** How long a track waits for its Opus download before it plays AAC. */
private const val OPUS_WAIT_MILLIS = 15_000L

/** The edge of the cover asked for the lock screen, sharp on the largest Control Centre tile. */
private const val LOCK_SCREEN_ARTWORK_PIXELS = 1200

object IosPlayer {
    private const val TAG = "IosPlayer"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    // Paused on the ended item, not dropping it: a repeat-one rewind could otherwise start the item the queue
    // player is about to drop, and stop silently with the state saying it plays. `advance` unloads it at the end.
    private val players = listOf(AVQueuePlayer(), AVQueuePlayer()).onEach { it.actionAtItemEnd = AVPlayerActionAtItemEndPause }

    /** The player of the current track. The other one is idle, holds the prepared next track, or plays out a crossfade. */
    private var player = players[0]
    private val idlePlayer get() = players.first { it !== player }

    /** The item of the current track: only its end moves the queue on. */
    private var activeItem: AVPlayerItem? = null

    /** The [PlayerTrack.streamId] the player's item has opened: songs inside the same video go on playing it. */
    private var openStream: String? = null

    /** Waits for the exact end of a song inside a video, which no notification tells. */
    private var songEndJob: Job? = null

    /** The stored settings, read once at start and then kept current, so that no later read blocks the main thread. */
    private val settings: StateFlow<Preferences> =
        PlatformContext.INSTANCE.dataStore.let { dataStore ->
            val stored =
                try {
                    runBlocking(ioDispatcher) { dataStore.data.first() }
                } catch (e: Throwable) {
                    Logger.w("Could not read the settings", e, TAG)
                    emptyPreferences()
                }
            dataStore.data.catch { Logger.w("Could not follow the settings", it, TAG) }.stateIn(scope, SharingStarted.Eagerly, stored)
        }

    private fun <T> setting(key: Preferences.Key<T>, default: T): T = settings.value[key] ?: default

    private fun <T> storeSetting(key: Preferences.Key<T>, value: T) {
        scope.launch { PlatformContext.INSTANCE.safeDataStoreEdit { it[key] = value } }
    }

    /** The long videos whose songs were put in the queue, as they were queued, by id. Main thread only. */
    private val videos = mutableMapOf<String, PlayerTrack>()

    /** The track YouTube knows: the whole video for a song inside one. */
    fun videoOf(track: PlayerTrack): PlayerTrack = if (track.isInVideo) videos[track.streamId] ?: track.videoOfSong() else track

    // As on Android: the repeat mode always comes back, the shuffle only when the setting asks for it.
    private val mutableState =
        MutableStateFlow(
            PlayerState(
                shuffle = setting(RememberShuffleAndRepeatKey, true) && setting(ShuffleModeKey, false),
                repeatMode = RepeatMode.entries.firstOrNull { it.persisted == setting(RepeatModeKey, 0) } ?: RepeatMode.OFF,
                autoplay = setting(AutoplayKey, true),
            ),
        )

    private val clock = TimeSource.Monotonic.markNow()
    private val nowMs get() = clock.elapsedNow().inWholeMilliseconds
    private var savedAtMs = 0L
    private val playTime =
        PlayTimeTracker(
            thresholdMs = { (setting(HistoryDuration, 30f) * 1000).toLong() },
            onThresholdReached = ::registerPlayback,
            onFinished = ::recordListen,
        )
    private val scrobbler = ScrobbleManager(scope)
    private var loadJob: Job? = null
    private var artwork: MPMediaItemArtwork? = null
    private var failedInARow = 0

    /** Where the loaded track started: [failedInARow] only clears once it has really played on from there. */
    private var openedAtSeconds = 0.0

    /** Like ExoPlayer's playWhenReady: a pause while the stream is still resolved keeps the track paused once it opens. */
    private var playWhenLoaded = true
    internal val playsWhenLoaded: Boolean get() = playWhenLoaded

    /** The track that already got a fresh stream after failing mid-play; a second failure skips or stops. */
    private var retriedFailureOf: String? = null

    /** Empty until [attach]. */
    internal val database = MutableStateFlow<MusicDatabase?>(null)
    private var connectivity: NetworkConnectivityObserver? = null
    // The stored song only steers the extraction: a library that cannot be read must not stop playback.
    private val streamResolver =
        SongStreamResolver { id ->
            try {
                database.value?.songEntity(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.w("Could not read the stored song $id", e, TAG)
                null
            }
        }

    private val store: QueueStore = IosQueueStore()
    private var saveJob: Job? = null

    /** Where the next track put into the player starts: the restored position, or a seek made while nothing was loaded. */
    private var pendingStartSeconds = 0.0

    /** The shared queue the tracks came from; it is asked for more when the upcoming tracks run low. */
    private var sourceQueue: Queue? = null
    private var queueJob: Job? = null
    private var pageJob: Job? = null

    /** The last track similar songs were asked for, so that an empty answer is not asked for again. */
    private var autoplaySeed: String? = null

    private val mutableEvents = MutableSharedFlow<PlayerEvent>(extraBufferCapacity = 64)
    internal val events: Flow<PlayerEvent> = mutableEvents

    private val mutablePlaybackFailures = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** The title of a track that failed to play, for a notice; only the first of a run of skipped failures. */
    val playbackFailures: Flow<String> = mutablePlaybackFailures
    internal val queueTitle = MutableStateFlow<String?>(null)
    internal val streamClient = MutableStateFlow<String?>(null)
    internal val volume = MutableStateFlow(1f)

    /** What audio normalization leaves of the current track's level; AVPlayer has no gain stage, so it is part of the volume. */
    private var normalization = 1f

    /** What the sleep timer's fade-out leaves of the level. */
    private var sleepMultiplier = 1f

    /** What a running crossfade has let in of the track that is fading in. */
    private var crossfadeGain = 1f
    private val outputVolume get() = volume.value * normalization * sleepMultiplier * crossfadeGain

    val sleepTimer =
        SleepTimerCore(
            scope = scope,
            durationMs = { mutableState.value.durationSeconds.takeIf { it > 0 }?.let { (it * 1000).toLong() } },
            positionMs = { (mutableState.value.positionSeconds * 1000).toLong() },
            pause = { pause() },
            onVolumeMultiplierChanged = { multiplier ->
                sleepMultiplier = multiplier
                // Not at once: a timer that runs out puts the level back up before it pauses, and that
                // must only be heard by the next resume. By then the pause is fading the output out.
                scope.launch { if (fadeJob?.isActive != true) player.volume = outputVolume }
            },
        )
    internal val isMuted = MutableStateFlow(false)

    /** Not stored: every launch starts at normal speed. */
    internal var speed = 1f
        private set

    /** This device's own player: what the player itself, Connect and Listen Together go by. */
    internal val localState: StateFlow<PlayerState> = mutableState.asStateFlow()

    /** What the app shows: this device's player, or the Connect device it plays on. */
    val state: StateFlow<PlayerState> =
        combine(mutableState, IosConnectRemote.state) { local, remote -> remote ?: local }
            .stateIn(scope, SharingStarted.Eagerly, mutableState.value)

    private var localDepth = 0

    /**
     * Runs [block] on this device's player even while it plays on another Connect device: for the
     * commands Connect and Listen Together give this device.
     */
    internal fun <T> local(block: () -> T): T {
        localDepth++
        try {
            return block()
        } finally {
            localDepth--
        }
    }

    /** The Connect device the app's commands go to instead of this device's player. */
    private val remote: IosConnectRemote? get() = IosConnectRemote.takeIf { localDepth == 0 && it.target != null }

    /** The position now, for sync code that cannot wait for the half-second tick that moves [state]. */
    internal val livePositionSeconds: Double
        get() = if (player.currentItem == null || mutableState.value.isLoading) mutableState.value.positionSeconds else songPosition()

    /**
     * The position now, at the playing speed, for views drawn every frame; null while a Connect device plays
     * or a track loads, when only [state] knows where playback is.
     */
    val framePositionSeconds: Double?
        get() = if (remote != null || player.currentItem == null || mutableState.value.isLoading) null else songPosition()

    /** The player's position in the current track, which may start later in its stream. */
    private fun songPosition(): Double =
        mutableState.value.current.let { track ->
            val position = secondsOf(player.currentTime())
            if (track?.isInVideo == true) (position - track.startSeconds).coerceIn(0.0, track.durationSeconds) else position
        }

    /**
     * Counts seeks and track changes, bumped before the state that shows them, so that a view can tell
     * a jump of the position from the position moving on.
     */
    var discontinuities: Int = 0
        private set

    init {
        InnerTubeXPlayer.initialize(PlatformContext.INSTANCE, NoTokenProvider)
        AVAudioSession.sharedInstance().setCategory(AVAudioSessionCategoryPlayback, error = null)

        players.forEach { observed ->
            observed.addPeriodicTimeObserverForInterval(seconds(0.5), dispatch_get_main_queue()) { time ->
                if (observed !== player) return@addPeriodicTimeObserverForInterval
                // With nothing loaded the position is the one playback will start from.
                val item = player.currentItem ?: return@addPeriodicTimeObserverForInterval
                val track = mutableState.value.current
                val inVideo = track?.isInVideo == true
                val duration = durationOf(item, track)
                // currentTime, not the tick's time: right after a seek to another song it already says where playback goes.
                val position = if (inVideo) songPosition() else secondsOf(time)
                // A stall can report the length as unknown again: keep the one already shown.
                mutate { it.copy(positionSeconds = position, durationSeconds = duration.takeIf { d -> d > 0 } ?: it.durationSeconds) }
                publishNowPlaying()
                if (inVideo) songEndTick(duration - position)
                // A file read as twice its length has only silence after the track's own end, and no end notification there.
                // currentTime, not the tick's time: after a repeat-one seek to 0 it already says where playback goes.
                val cut = !inVideo && duration > 0 && duration < secondsOf(item.duration)
                if (cut && mutableState.value.isPlaying && !mutableState.value.isLoading && secondsOf(player.currentTime()) >= duration) {
                    advance(userInitiated = false)
                    return@addPeriodicTimeObserverForInterval
                }
                // An item that opens and then dies within seconds is no success that ends a run of failures.
                if (failedInARow != 0 && mutableState.value.isPlaying && position - openedAtSeconds >= 3) failedInARow = 0
                // So that an app killed mid-track comes back near where it was.
                if (mutableState.value.isPlaying && nowMs - savedAtMs >= POSITION_SAVE_INTERVAL_MILLIS) scheduleSave()
                crossfadeTick()
            }
        }
        restore()
        scope.launch {
            // A profile chosen mid-song, or the beat analysis turned on, also applies to what is already loaded.
            combine(IosEqualizer.profile, IosEqualizer.analysis) { profile, analysis -> profile != null || analysis }
                .collect { wanted -> if (wanted) players.forEach { loaded -> loaded.currentItem?.let(IosEqualizer::process) } }
        }
        scope.launch {
            IosEqualizer.sing.drop(1).collect { players.forEach { loaded -> loaded.currentItem?.let { IosEqualizer.process(it, renew = true) } } }
        }
        scope.launch {
            settings
                .map {
                    it[DynamicBackgroundBeatKey] == true &&
                        (it[PlayerBackgroundStyleKey] ?: PlayerBackgroundStyle.DYNAMIC.name) == PlayerBackgroundStyle.DYNAMIC.name
                }.distinctUntilChanged()
                .collect { IosEqualizer.analysis.value = it }
        }
        scope.launch {
            settings.map { it[AutoplayKey] ?: true }.distinctUntilChanged().collect { enabled -> mutate { it.copy(autoplay = enabled) } }
        }
        scope.launch {
            // A scrobble that is already waiting must not go out after the switch was turned off.
            settings.map { it[EnableLastFMScrobblingKey] ?: false }.distinctUntilChanged().collect { if (!it) scrobbler.destroy() }
        }
        scope.launch {
            // Turning the persistent queue off removes the saved one, turning it on saves the current one.
            settings.map { it[PersistentQueueKey] ?: true }.distinctUntilChanged().drop(1).collect { scheduleSave() }
        }
        scope.launch {
            val wanted =
                settings
                    .map { (it[AudioNormalizationKey] ?: true) to it[LoudnessLevelKey].toEnum(LoudnessLevel.BALANCED) }
                    .distinctUntilChanged()
            // The format row is written when the stream is resolved, which can be after the track became current.
            combine(mutableState.map { it.current?.streamId }.distinctUntilChanged(), database, wanted) { id, database, (enabled, level) ->
                if (id == null || database == null || !enabled) {
                    flowOf(1f)
                } else {
                    database.format(id).map { attenuationOf(normalizationGainMb(it?.loudnessDb, it?.perceptualLoudnessDb, level.targetLufs)) }
                }
            }.flatMapLatest { it }
                .catch { Logger.w("Could not read the loudness", it, TAG) }
                .distinctUntilChanged()
                .collect {
                    normalization = it
                    // A running fade picks the new level up on its next step.
                    if (fadeJob?.isActive != true) player.volume = outputVolume
                }
        }
        val notifications = NSNotificationCenter.defaultCenter
        // Not for the track a crossfade is fading out: the queue moved on when the fade began.
        notifications.addObserverForName(AVPlayerItemDidPlayToEndTimeNotification, null, NSOperationQueue.mainQueue) { notification ->
            if (notification?.`object` == activeItem) advance(userInitiated = false)
        }
        notifications.addObserverForName(AVPlayerItemFailedToPlayToEndTimeNotification, null, NSOperationQueue.mainQueue) { notification ->
            if (notification?.`object` == activeItem) {
                val position = livePositionSeconds
                endCrossfade()
                val failed = mutableState.value
                val track = failed.current
                val reason = ((notification?.userInfo?.get(AVPlayerItemFailedToPlayToEndTimeErrorKey) as? NSError) ?: player.currentItem?.error)?.localizedDescription
                Logger.w("Stream of ${track?.id} failed at $position s: $reason", tag = TAG)
                // The URL may have expired during a long pause, or the network dropped: resolve a fresh one, once.
                // The retry stays the same listen and, as load keeps playWhenReady on, sends no pause to Connect or Listen Together.
                if (track != null && retriedFailureOf != track.id) {
                    retriedFailureOf = track.id
                    streamResolver.cache.invalidate(track.streamId)
                    IosSongCache.discard(track.streamId)
                    if (activeItem?.asset.isOpusFile) IosOpusStream.reject(track.streamId)
                    load(failed.index, startSeconds = position, keepListen = true)
                    return@addObserverForName
                }
                mutate { it.copy(isPlaying = false, error = reason) }
                publishNowPlaying()
                if (track == null) return@addObserverForName
                // As for a track that does not open: one notice per run, and the skips end after a few failures
                // (or one pass over a short queue), so that streams that keep dying mid-play cannot skip on forever.
                if (failedInARow == 0) mutablePlaybackFailures.tryEmit(track.title)
                // The default must match BoolSetting.AUTO_SKIP_NEXT_ON_ERROR in the presentation module's Settings.kt.
                if (setting(AutoSkipNextOnErrorKey, true) && ++failedInARow < minOf(failed.queue.size, MAX_MID_PLAY_FAILURES)) advance(userInitiated = true)
            }
        }
        // The system stops the player without asking: a call, an alarm, headphones pulled out.
        players.forEach { observed ->
            notifications.addObserverForName(AVPlayerRateDidChangeNotification, observed, NSOperationQueue.mainQueue) { _ ->
                // Not the player's own stops: unloading a track. A track's end also stops it, harmlessly: `advance` follows.
                if (observed === player && player.rate == 0f && !unloading && player.currentItem != null) halted()
            }
        }
        notifications.addObserverForName(AVAudioSessionInterruptionNotification, null, NSOperationQueue.mainQueue) { notification ->
            val type = (notification?.userInfo?.get(AVAudioSessionInterruptionTypeKey) as? NSNumber)?.unsignedIntegerValue
            if (type == AVAudioSessionInterruptionTypeBegan) {
                resumesAfterInterruption = mutableState.value.isPlaying || haltedAt?.let { it.elapsedNow() < 1.seconds } == true
                player.pause()
                halted()
            } else if (type == AVAudioSessionInterruptionTypeEnded) {
                val options = (notification?.userInfo?.get(AVAudioSessionInterruptionOptionKey) as? NSNumber)?.unsignedIntegerValue ?: 0uL
                if (resumesAfterInterruption && options and AVAudioSessionInterruptionOptionShouldResume != 0uL) resume()
                resumesAfterInterruption = false
            }
        }

        val commands = MPRemoteCommandCenter.sharedCommandCenter()
        commands.playCommand.addTargetWithHandler { _ -> resume(); MPRemoteCommandHandlerStatusSuccess }
        commands.pauseCommand.addTargetWithHandler { _ -> pause(); MPRemoteCommandHandlerStatusSuccess }
        commands.togglePlayPauseCommand.addTargetWithHandler { _ -> togglePlayPause(); MPRemoteCommandHandlerStatusSuccess }
        // A Listen Together guest follows the host and may not skip or seek, here as in the app.
        val guest = { IosPlayerController.shouldBlockPlaybackChanges?.invoke() == true }
        commands.nextTrackCommand.addTargetWithHandler { _ ->
            if (guest()) return@addTargetWithHandler MPRemoteCommandHandlerStatusCommandFailed
            next()
            MPRemoteCommandHandlerStatusSuccess
        }
        commands.previousTrackCommand.addTargetWithHandler { _ ->
            if (guest()) return@addTargetWithHandler MPRemoteCommandHandlerStatusCommandFailed
            previous()
            MPRemoteCommandHandlerStatusSuccess
        }
        commands.changePlaybackPositionCommand.addTargetWithHandler { event ->
            if (guest()) return@addTargetWithHandler MPRemoteCommandHandlerStatusCommandFailed
            (event as? MPChangePlaybackPositionCommandEvent)?.let { seek(it.positionTime) }
            MPRemoteCommandHandlerStatusSuccess
        }
        // Shuffle and repeat stay in the app; the like is set up by IosPlayerController, which knows the library.
        commands.changeShuffleModeCommand.enabled = false
        commands.changeRepeatModeCommand.enabled = false
    }

    /** Gives the player the library, so that live streams are resolved with the stored song and leave their song and format rows. */
    fun attach(database: MusicDatabase, connectivity: NetworkConnectivityObserver) {
        this.database.value = database
        this.connectivity = connectivity
    }

    /** Lets the app play on another Connect device: [state] then shows it and the app's commands go to it. */
    fun attachConnect(playback: ConnectPlayback) = IosConnectRemote.attach(playback)

    /** The new queue keeps the shuffle only when the setting asks for it. */
    fun play(tracks: List<PlayerTrack>, startIndex: Int) {
        if (remote?.play(tracks, startIndex) == true) return
        queueJob?.cancel()
        start(tracks, startIndex, emptyList(), shuffle = keepsShuffle())
    }

    /** As on Android: a new queue only stays shuffled when the setting asks for it. */
    private fun keepsShuffle(): Boolean = setting(PersistentShuffleAcrossQueuesKey, false) && mutableState.value.shuffle

    /** [queue]'s first page, as [playQueue] plays it. */
    internal suspend fun initialStatus(queue: Queue): Queue.Status = queue.getInitialStatus().visible()

    /** Without the songs the Hide explicit and Hide video songs settings leave out. */
    private fun Queue.Status.visible(): Queue.Status =
        filterExplicit(setting(HideExplicitKey, false)).filterVideoSongs(setting(HideVideoSongsKey, false))

    private fun List<MediaMetadata>.visible(): List<MediaMetadata> =
        filterExplicit(setting(HideExplicitKey, false)).filterVideoSongs(setting(HideVideoSongsKey, false))

    /**
     * Plays [queue] from its first page; later pages are appended as playback gets near the end. A
     * queue that names its first track plays that one at once and gets the others when they arrive.
     */
    internal fun playQueue(queue: Queue, shuffled: Boolean? = null) {
        if (remote?.playQueue(queue) == true) return
        queueJob?.cancel()
        // A pause sent before the first page arrives (Connect's playQueue with play off) holds the new queue.
        playWhenLoaded = true
        val shuffle = shuffled ?: keepsShuffle()
        val preload = queue.preloadItem?.toPlayerTrack()
        // The queue's own tracks are on their way: no similar songs for the lone first track.
        if (preload != null) start(listOf(preload), 0, emptyList(), noSimilarSongsFor = preload.id, shuffle = shuffle)
        queueJob = scope.launch {
            val status =
                try {
                    queue.getInitialStatus().visible()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Logger.e("Could not load the queue", e, TAG)
                    // The preloaded track plays on by itself.
                    if (preload == null) {
                        mutate { it.copy(error = e.message ?: e.toString()) }
                    } else if (mutableState.value.current?.streamId == preload.streamId) {
                        autoplaySeed = null
                        loadMoreIfNeeded()
                    }
                    return@launch
                }
            val tracks = status.items.map { it.toPlayerTrack() }
            if (preload == null) {
                start(
                    tracks, status.mediaItemIndex, emptyList(), status.title, queue, status.position / 1000.0,
                    playNow = playWhenLoaded,
                    shuffle = shuffle,
                )
                return@launch
            }
            // By the stream: the preloaded video may be in its songs by now, and a song inside a video is queued as the video.
            if (mutableState.value.current?.streamId != preload.streamId) return@launch
            val at = tracks.indexOfFirst { it.id == preload.streamId }
            val before = tracks.take(at.coerceAtLeast(0))
            val after = tracks.drop(at + 1)
            pageJob?.cancel()
            autoplaySeed = null
            sourceQueue = queue
            status.title?.let { queueTitle.value = it }
            // The preloaded entry stays as it is, with anything queued behind it meanwhile, so that it keeps playing.
            mutate { state ->
                state.editUnshuffled { it.copy(queue = before + it.queue + after, index = it.index + before.size) }
            }
            // Only its artists come from the queue's entry of it, when the row it was started from named none.
            val artists = status.items.getOrNull(at)?.artists.orEmpty()
            if (preload.artist == null && artists.isNotEmpty()) preload.metadata?.copy(artists = artists)?.let(::nameArtists)
            loadMoreIfNeeded()
        }
    }

    /** Replaces the queue. With [playNow] off the start track is only loaded by the next [resume]. */
    internal fun start(
        tracks: List<PlayerTrack>,
        startIndex: Int,
        autoplayTracks: List<PlayerTrack>,
        title: String? = null,
        source: Queue? = null,
        startSeconds: Double = 0.0,
        playNow: Boolean = true,
        noSimilarSongsFor: String? = null,
        shuffle: Boolean = keepsShuffle(),
    ) {
        if (tracks.isEmpty()) return
        pageJob?.cancel()
        autoplaySeed = noSimilarSongsFor
        sourceQueue = source
        queueTitle.value = title
        mutate { old ->
            val fresh =
                PlayerState(
                    queue = tracks,
                    index = startIndex.coerceIn(tracks.indices),
                    positionSeconds = startSeconds,
                    repeatMode = old.repeatMode,
                    autoplay = old.autoplay,
                    autoplayQueue = autoplayTracks,
                    knownVideo = old.knownVideo,
                )
            if (!shuffle) return@mutate fresh
            // Every other track is still to come, also those listed before the start track.
            val first = fresh.index
            fresh.copy(
                queue = listOf(tracks[first]) + tracks.filterIndexed { i, _ -> i != first }.shuffled(),
                index = 0,
                shuffle = true,
                unshuffledQueue = tracks,
            )
        }
        failedInARow = 0
        if (playNow) {
            load(mutableState.value.index, startSeconds = startSeconds)
        } else {
            unload()
            pendingStartSeconds = startSeconds
        }
    }

    /** Continues after the current track with the radio of that track. */
    internal fun startRadio() {
        if (remote?.startRadio() == true) return
        val current = mutableState.value.current ?: return
        queueJob?.cancel()
        queueJob = scope.launch {
            val radio = YouTubeQueue(WatchEndpoint(videoId = current.streamId))
            val status =
                try {
                    radio.getInitialStatus().visible()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Logger.w("Could not load the radio of ${current.id}", e, TAG)
                    return@launch
                }
            val tracks = status.items.filter { it.id != current.streamId }.map { it.toPlayerTrack() }
            if (tracks.isEmpty() || mutableState.value.current?.streamId != current.streamId) return@launch
            pageJob?.cancel()
            sourceQueue = radio
            status.title?.let { queueTitle.value = it }
            mutate { it.withRadio(tracks) }
        }
    }

    fun togglePlayPause() {
        if (remote?.togglePlayPause() == true) return
        if (mutableState.value.isPlaying) pause() else resume()
    }

    fun resume() {
        if (remote?.setPlaying(true) == true) return
        playWhenLoaded = true
        // The end of the queue unloads the item, and a failed load leaves none.
        if (player.currentItem == null) {
            // A pause made while the track loads may still be fading: it must not stop the track once it opens.
            fadeJob?.cancel()
            player.volume = outputVolume
            if (!mutableState.value.isLoading) load(mutableState.value.index, startSeconds = pendingStartSeconds)
            return
        }
        fadeJob?.cancel()
        // Mid fade-out the player is still running: fade back up from where it is.
        if (player.rate == 0f) player.volume = 0f
        if (!startPlayer()) return
        fade(to = 1f)
        mutate { it.copy(isPlaying = true, error = null) }
        publishNowPlaying()
    }

    private var fadeJob: Job? = null

    /** Ramps the output to [to] (a share of the user's volume) in a quarter of a second, then runs [then]. */
    private fun fade(to: Float, then: () -> Unit = {}) {
        fadeJob?.cancel()
        fadeJob = scope.launch {
            val from = player.volume
            for (step in 1..FADE_STEPS) {
                player.volume = from + (outputVolume * to - from) * step / FADE_STEPS
                delay(FADE_STEP_MILLIS)
            }
            then()
        }
    }

    private var sessionRetryJob: Job? = null

    /**
     * Whether the player started now. When the audio session can't be had (a call or another app is just letting
     * go of it), it is asked for again a few times while playback is still wanted, and only then given up on.
     */
    private fun startPlayer(): Boolean {
        sessionRetryJob?.cancel()
        // Every time, not only on load: after a call or another app's playback the session can be inactive,
        // and play() would then start and stop at once, flipping the button to pause and back.
        if (activateSession()) {
            runPlayer()
            return true
        }
        player.volume = outputVolume
        mutate { it.copy(isPlaying = false) }
        publishNowPlaying()
        sessionRetryJob = scope.launch {
            for (wait in SESSION_RETRY_MILLIS) {
                delay(wait)
                if (!playWhenLoaded || player.currentItem == null) return@launch
                if (activateSession()) {
                    runPlayer()
                    mutate { it.copy(isPlaying = true, error = null) }
                    publishNowPlaying()
                    return@launch
                }
            }
            // The session error's own text is an OSStatus code, not something to show.
            mutate { it.copy(isPlaying = false, error = "Another app is using audio") }
            publishNowPlaying()
        }
        return false
    }

    private fun runPlayer() {
        player.play()
        // play() always starts at normal speed.
        if (speed != 1f) player.rate = speed
    }

    private fun activateSession(): Boolean {
        if (setSessionActive()) return true
        // The category can be lost (the media services were reset): set it again and ask once more.
        AVAudioSession.sharedInstance().setCategory(AVAudioSessionCategoryPlayback, error = null)
        return setSessionActive()
    }

    private fun setSessionActive(): Boolean =
        memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            AVAudioSession.sharedInstance().setActive(true, error.ptr)
        }

    /** When [halted] last stopped a playing track: the rate change can arrive before the interruption that caused it. */
    private var haltedAt: TimeMark? = null

    /** Whether the track was playing when an interruption (a call, an alarm) began. */
    private var resumesAfterInterruption = false

    fun pause() {
        if (remote?.setPlaying(false) == true) return
        playWhenLoaded = false
        mutate { it.copy(isPlaying = false) }
        publishNowPlaying()
        fade(to = 0f) {
            // A skip during the fade has started the next track: leave it playing.
            if (!mutableState.value.isPlaying) player.pause()
            player.volume = outputVolume
        }
        // Only now that the fade is on its way: the track that was fading in goes down from where it is.
        endCrossfade()
    }

    /**
     * The player stopped without [pause]: the state follows, so that the time is no longer counted as
     * played. Not while a track loads, which has its own answer when the item has opened.
     */
    private fun halted() {
        if (!mutableState.value.isPlaying) return
        haltedAt = TimeSource.Monotonic.markNow()
        fadeJob?.cancel()
        endCrossfade()
        player.volume = outputVolume
        // If the stop was the item failing, say so instead of only flipping the button.
        val failure = player.currentItem?.takeIf { it.status == AVPlayerItemStatusFailed }?.error?.localizedDescription
        mutate { it.copy(isPlaying = false, error = failure ?: it.error) }
        publishNowPlaying()
    }

    fun next() {
        if (remote?.next() == true) return
        advance(userInitiated = true)
    }

    fun previous() {
        if (remote?.previous() == true) return
        val state = mutableState.value
        // Like most players: restart the track unless it has only just begun.
        if (state.positionSeconds > 3 || state.index <= 0) {
            seek(0.0)
            resume()
        } else {
            load(state.index - 1)
        }
    }

    fun seek(seconds: Double) {
        if (remote?.seek(seconds) == true) return
        endCrossfade()
        val start = mutableState.value.current?.startSeconds ?: 0
        if (player.currentItem == null) pendingStartSeconds = seconds else seekStream(start + seconds)
        discontinuities++
        mutate { it.copy(positionSeconds = seconds) }
        mutableEvents.tryEmit(PlayerEvent.Seek(((start + seconds) * 1000).toLong()))
    }

    /** Moves the player to [position] of its item; exactly there for a song inside a video, which must not start in the one before. */
    private fun seekStream(position: Double) {
        if (mutableState.value.current?.isInVideo == true) {
            player.seekToTime(seconds(position), toleranceBefore = seconds(0.0), toleranceAfter = seconds(0.5))
        } else {
            player.seekToTime(seconds(position))
        }
    }

    /** [seek] in the whole video while one of its songs plays: to the song of the queue that is at [seconds], if any. */
    internal fun seekInVideo(seconds: Double) {
        val state = mutableState.value
        val current = state.current
        if (current?.isInVideo != true) return seek(seconds)
        fun PlayerTrack.holds() = streamId == current.streamId && seconds >= startSeconds && seconds < startSeconds + durationSeconds
        val index = if (current.holds()) state.index else state.queue.indexOfFirst { it.holds() }
        if (index < 0) return
        if (index == state.index) seek(seconds - current.startSeconds) else load(index, startSeconds = seconds - state.queue[index].startSeconds)
    }

    /** Gives back what an earlier launch knew of a video, which the songs in the queue and the library do not tell. */
    fun rememberVideo(video: PlayerTrack) {
        if (video.id !in videos) videos[video.id] = video
    }

    /** The artist a tracklist names for [track]; null when it only has the video's channel for one. */
    fun performerOf(track: PlayerTrack): String? = track.artist?.takeUnless { track.isInVideo && it == videoOf(track).artist }

    /** The line under the title of a song inside a video: the video, and its channel when the artist is someone else. */
    fun videoLine(track: PlayerTrack): String? {
        if (!track.isInVideo) return null
        val video = videoOf(track)
        return listOfNotNull(video.title, video.artist.takeIf { performerOf(track) != null }).joinToString(" · ")
    }

    /** Puts the songs of the video [videoId] in its place in the queue. False when it is not there, or plays and is still loading. */
    fun splitVideo(videoId: String, entries: List<TracklistEntry>): Boolean {
        val state = mutableState.value
        val playing = state.current?.id == videoId
        val at = if (playing) state.index else state.queue.indexOfFirst { it.id == videoId }
        val video = state.queue.getOrNull(at)
        if (remote != null || video == null || entries.isEmpty() || (playing && state.isLoading)) return false
        val seconds = state.durationSeconds.takeIf { playing && it > 0 } ?: video.durationSeconds
        videos[videoId] = video.copy(durationSeconds = seconds)
        mutate { it.withSplit(entries.toSongs(video, seconds), at) }
        publishNowPlaying()
        return true
    }

    /** Puts the video [videoId] back as one track in the place of its songs, all of them: where it plays, else where the first is. */
    fun joinVideo(videoId: String) {
        fun PlayerTrack.isPart() = isInVideo && streamId == videoId
        val before = mutableState.value
        val playing = before.current?.takeIf { it.isPart() }
        val at = if (playing != null) before.index else before.queue.indexOfFirst { it.isPart() }
        if (remote != null || at < 0) return
        val known = videoOf(before.queue[at])
        // A video known from its songs only ends with the last of them.
        val end = before.queue.filter { it.isPart() }.maxOf { it.startSeconds + it.durationSeconds }
        val video = if (known.durationSeconds > 0) known else known.copy(durationSeconds = end)
        fun List<PlayerTrack>.withVideoAt(at: Int) =
            withIndex().filter { (index, track) -> index == at || !track.isPart() }.map { (index, track) -> if (index == at) video else track }
        if (playing != null) discontinuities++
        mutate { state ->
            val first = state.unshuffledQueue.indexOfFirst { it.isPart() }
            val joined =
                state.copy(
                    queue = state.queue.withVideoAt(at),
                    index = state.queue.take(state.index).filterIndexed { index, track -> index == at || !track.isPart() }.size,
                    unshuffledQueue = if (first < 0) state.unshuffledQueue else state.unshuffledQueue.withVideoAt(first),
                )
            if (playing == null) joined else joined.copy(positionSeconds = state.positionSeconds + playing.startSeconds, durationSeconds = video.durationSeconds)
        }
        publishNowPlaying()
    }

    /** Takes all songs of the video [videoId] out of the queue, which goes on with what follows when one of them played. */
    fun removeVideo(videoId: String) {
        if (remote != null) return
        fun PlayerTrack.stays() = !(isInVideo && streamId == videoId)
        edit { state ->
            val queue = state.queue.filter { it.stays() }
            state.copy(
                queue = queue,
                index = state.queue.take(state.index).count { it.stays() }.coerceAtMost(queue.lastIndex),
                unshuffledQueue = state.unshuffledQueue.filter { it.stays() },
            )
        }
    }

    /** [tracks] as the queue lists them, see [QueueTreeRow]; [folded] are the ids of the videos whose songs are hidden. */
    fun queueRows(tracks: List<PlayerTrack>, folded: Set<String>): List<QueueTreeRow> = queueTree(tracks, folded, ::videoOf)

    /** [move] counts from the start of the queue. */
    fun moveQueueItems(move: QueueMove) {
        if (remote == null) mutate { it.withMoved(move) }
    }

    // Connect and Listen Together play whole videos only, so this is what they are told, and what their commands count by.

    private var joinedQueue: Pair<List<PlayerTrack>, JoinedQueue>? = null
    private var joinedUnshuffled: Pair<List<PlayerTrack>, JoinedQueue>? = null

    /** [state] with the songs inside videos put back together; the queue is only gone over when it has changed. */
    internal fun whole(state: PlayerState): PlayerState {
        val queue = joinedQueue?.takeIf { it.first === state.queue } ?: (state.queue to JoinedQueue(state.queue, ::videoOf)).also { joinedQueue = it }
        val unshuffled =
            joinedUnshuffled?.takeIf { it.first === state.unshuffledQueue }
                ?: (state.unshuffledQueue to JoinedQueue(state.unshuffledQueue, ::videoOf)).also { joinedUnshuffled = it }
        return state.whole(queue.second, unshuffled.second)
    }

    /** Makes the queue what [whole] says it is, before a command that counts its entries. */
    internal fun joinAll() {
        if (mutableState.value.queue.any { it.isInVideo }) mutate { whole(it) }
    }

    fun jumpTo(index: Int) {
        if (remote?.jumpTo(index) == true) return
        load(index)
    }

    internal fun setSpeed(value: Float) {
        speed = value
        if (mutableState.value.isPlaying) {
            player.rate = value
            fadingPlayer?.rate = value
        }
        publishNowPlaying()
        mutableEvents.tryEmit(PlayerEvent.PlaybackParametersChanged(value, 1f))
    }

    internal fun setVolume(value: Float) {
        volume.value = value.coerceIn(0f, 1f)
        player.volume = outputVolume
        scheduleSave()
    }

    internal fun setMuted(muted: Boolean) {
        isMuted.value = muted
        players.forEach { it.muted = muted }
    }

    internal fun refreshMetadata(metadata: MediaMetadata) = mutate { it.withMetadataRefreshed(metadata) }

    /** Held while a song's row is written, so that [record] and [nameArtists] cannot each miss what the other brings. */
    private val songRow = Mutex()

    /** Gives the queue's entries of [metadata]'s song its artists, and the library's row too when it was stored without any. */
    private fun nameArtists(metadata: MediaMetadata) {
        refreshMetadata(metadata)
        database.value?.query {
            // insert() leaves a song that has its artists alone; one not stored yet is left for record().
            songRow.withLock { if (getSongById(metadata.id) != null) insert(metadata) }
        }
    }

    /** Applies a queue edit; when it leaves another track current, that one is loaded. */
    internal fun edit(change: (PlayerState) -> PlayerState) {
        val before = mutableState.value.current
        mutate(change = change)
        val after = mutableState.value
        when {
            after.current == before -> Unit
            after.current == null -> stop()
            else -> load(after.index)
        }
    }

    fun playNext(tracks: List<PlayerTrack>) {
        if (remote?.playNext(tracks) == true) return
        if (mutableState.value.current == null) play(tracks, 0) else mutate { it.withPlayNext(tracks) }
    }

    fun addToQueue(tracks: List<PlayerTrack>) {
        if (remote?.addToQueue(tracks) == true) return
        if (mutableState.value.current == null) play(tracks, 0) else mutate { it.withAdded(tracks) }
    }

    /** Moves the queue entry at [from] so that it ends up at index [to]. */
    fun moveQueueItem(from: Int, to: Int) {
        if (remote == null) mutate { it.withMoved(from, to) }
    }

    fun moveAutoplayItem(from: Int, to: Int) = if (remote != null) Unit else mutate { s ->
        if (from !in s.autoplayQueue.indices || to !in s.autoplayQueue.indices) s
        else s.copy(autoplayQueue = s.autoplayQueue.toMutableList().apply { add(to, removeAt(from)) })
    }

    /** Moves the autoplay entry at [offset] into the queue after the current track and plays it, so that autoplay does not play it again. */
    fun playAutoplayItem(offset: Int) {
        if (remote != null) return
        if (offset !in mutableState.value.autoplayQueue.indices) return
        mutate { s ->
            s.copy(
                queue = s.queue.take(s.index + 1) + s.autoplayQueue[offset] + s.queue.drop(s.index + 1),
                autoplayQueue = s.autoplayQueue.filterIndexed { i, _ -> i != offset },
            )
        }
        load(mutableState.value.index + 1)
    }

    fun removeQueueItem(index: Int) {
        if (remote != null) return
        val wasCurrent = index == mutableState.value.index
        mutate { it.withRemoved(index) }
        if (!wasCurrent) return
        if (mutableState.value.current == null) stop() else load(mutableState.value.index)
    }

    /** Whether the song's audio is in the cache, so it plays offline. */
    fun isCached(id: String): Boolean = IosSongCache.has(youTubeId(id))

    /** Puts an entry taken out with [removeQueueItem] back at [index]. */
    fun insertQueueItem(index: Int, track: PlayerTrack) {
        if (remote != null) return
        if (mutableState.value.current == null) play(listOf(track), 0) else mutate { it.withInserted(index, track) }
    }

    fun clearUpcoming() {
        if (remote == null) mutate { it.withUpcomingCleared() }
    }

    fun toggleShuffle() {
        if (remote?.setShuffle(shown?.shuffle != true) == true) return
        mutate { it.withShuffle(!it.shuffle) }
    }

    fun setRepeatMode(mode: RepeatMode) {
        if (remote?.setRepeat(mode) == true) return
        mutate { it.copy(repeatMode = mode) }
    }

    /** Off, then all, then one. */
    fun cycleRepeatMode() = setRepeatMode(RepeatMode.entries[((shown ?: mutableState.value).repeatMode.ordinal + 1) % RepeatMode.entries.size])

    /** What the remote device reports while one is played on. */
    private val shown: PlayerState? get() = remote?.let { IosConnectRemote.state.value }

    /** Autoplay is the stored setting, so the settings screen and the queue show the same switch. */
    fun toggleAutoplay() {
        val enabled = !mutableState.value.autoplay
        mutate { it.copy(autoplay = enabled) }
        storeSetting(AutoplayKey, enabled)
        loadMoreIfNeeded()
    }

    /** Stops playback and empties the queue; the shuffle, repeat and autoplay choices stay. */
    fun stop() {
        if (remote?.stop() == true) return
        queueJob?.cancel()
        pageJob?.cancel()
        autoplaySeed = null
        sourceQueue = null
        queueTitle.value = null
        unload()
        mutate {
            PlayerState(shuffle = it.shuffle, repeatMode = it.repeatMode, autoplay = it.autoplay)
        }
        publishNowPlaying()
        // The song an end-of-song timer waited for is gone.
        sleepTimer.notifySongTransition()
    }

    private fun advance(userInitiated: Boolean) {
        val before = mutableState.value
        var target = before.nextIndex(userInitiated)
        if (target == null && before.autoplay && before.autoplayQueue.isNotEmpty()) {
            mutate { it.withAutoplayAppended() }
            target = before.index + 1
        }
        when {
            // A skip past the last track leaves it playing, as on Android.
            target == null -> if (!userInitiated) {
                sleepTimer.notifySongTransition()
                // The old queue running out is no pause of a new queue whose first page is still on its way.
                val queueWantsPlay = playWhenLoaded && queueJob?.isActive == true
                pause()
                if (queueWantsPlay) playWhenLoaded = true
                // The ended item (or one read as twice its length, stopped at its cut, which would resume into its
                // silent tail) goes: the next resume loads it again.
                unloading = true
                player.replaceCurrentItemWithPlayerItem(null)
                unloading = false
            }
            // Repeat-one: the item is already loaded.
            target == before.index && player.currentItem != null -> {
                retriedFailureOf = null
                finishListen()
                scrobble(before)
                seek(0.0)
                if (sleepTimer.pauseWhenSongEnd.value) sleepTimer.notifySongTransition() else resume()
                // The seek told those who only know the whole video.
                if (before.current?.isInVideo != true) mutableEvents.tryEmit(PlayerEvent.MediaItemTransition(before.current?.toMediaMetadata(), TransitionReason.REPEAT))
            }
            else -> load(target, if (userInitiated) TransitionReason.SEEK else TransitionReason.AUTO)
        }
    }

    private var unloading = false

    private fun unload(keepListen: Boolean = false) {
        if (!keepListen) finishListen()
        loadJob?.cancel()
        songEndJob?.cancel()
        openStream = null
        // A pause fading out must not stop the track that is loaded next.
        fadeJob?.cancel()
        endCrossfade()
        discardPrepared()
        unloading = true
        player.pause()
        player.replaceCurrentItemWithPlayerItem(null)
        unloading = false
        player.volume = outputVolume
        artwork = null
        streamClient.value = null
        pendingStartSeconds = 0.0
    }

    private fun load(index: Int, reason: TransitionReason = TransitionReason.SEEK, startSeconds: Double = 0.0, keepListen: Boolean = false) {
        val track = mutableState.value.queue.getOrNull(index) ?: return
        if (track.isInVideo && track.streamId == openStream && player.currentItem != null && !mutableState.value.isLoading && !keepListen) {
            return playInOpenVideo(index, track, reason, startSeconds)
        }
        discontinuities++
        unload(keepListen)
        playWhenLoaded = true
        if (track.id != retriedFailureOf) retriedFailureOf = null
        // Kept until the item is in the player, so that a seek made while it loads moves the start.
        pendingStartSeconds = startSeconds
        if (sleepTimer.pauseWhenSongEnd.value) {
            // The timer ends with the song that was playing: the new track waits for the next resume,
            // which only loads it when nothing is marked as loading (the left track may have been).
            mutate(reason) {
                it.copy(
                    index = index,
                    isLoading = false,
                    isPlaying = false,
                    positionSeconds = startSeconds,
                    durationSeconds = track.durationSeconds,
                    error = null,
                )
            }
            sleepTimer.notifySongTransition()
            return
        }
        mutate(reason) {
            it.copy(index = index, isLoading = true, isPlaying = false, positionSeconds = startSeconds, durationSeconds = 0.0, error = null)
        }
        loadMoreIfNeeded()
        loadJob = scope.launch {
            try {
                val asset = announcedStreamAsset(track)
                val item =
                    try {
                        open(asset).also { if (asset.isOpusFile) IosOpusStream.opened(track.streamId, ok = true) }
                    } catch (e: ItemFailedException) {
                        // The URL may be a cached one that has stopped working: resolve a fresh one, once.
                        Logger.w("Stream of ${track.id} did not open, resolving it again", e, TAG)
                        streamResolver.cache.invalidate(track.streamId)
                        IosSongCache.discard(track.streamId)
                        if (asset.isOpusFile) IosOpusStream.opened(track.streamId, ok = false)
                        // Without an item a seek made meanwhile moves the start again.
                        player.replaceCurrentItemWithPlayerItem(null)
                        open(announcedStreamAsset(track))
                    }
                openStream = track.streamId
                openedAtSeconds = pendingStartSeconds
                pendingStartSeconds = 0.0
                // The user may have paused while the item was still opening.
                mutate { it.copy(isLoading = false, isPlaying = playWhenLoaded && player.rate != 0f, durationSeconds = durationOf(item, track)) }
                publishNowPlaying()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.e("Could not play ${track.id}", e, TAG)
                player.replaceCurrentItemWithPlayerItem(null)
                mutate { it.copy(isLoading = false, error = e.message ?: e.toString()) }
                // Only the first of a run: offline, the skip would otherwise name every song in the queue.
                if (failedInARow == 0) mutablePlaybackFailures.tryEmit(track.title)
                // Skips when the setting says so, and gives up after one failed pass over the queue (offline).
                // The default must match BoolSetting.AUTO_SKIP_NEXT_ON_ERROR in the presentation module's Settings.kt.
                val skip = setting(AutoSkipNextOnErrorKey, true)
                if (skip && ++failedInARow < mutableState.value.queue.size) advance(userInitiated = true)
                return@launch
            }
            loadArtwork(track)
        }
    }

    /** [load] for a song inside the video that is open already: the player only moves, or plays on when the song follows the last one. */
    private fun playInOpenVideo(index: Int, track: PlayerTrack, reason: TransitionReason, startSeconds: Double) {
        val target = track.startSeconds + startSeconds
        val runsOn = reason == TransitionReason.AUTO && abs(secondsOf(player.currentTime()) - target) < RUNS_ON_SECONDS
        songEndJob?.cancel()
        endCrossfade()
        discardPrepared()
        finishListen()
        retriedFailureOf = null
        openedAtSeconds = startSeconds
        playWhenLoaded = true
        discontinuities++
        mutate(reason) { it.copy(index = index, positionSeconds = startSeconds, durationSeconds = track.durationSeconds, error = null) }
        // After the state, which says that the track is inside a video.
        if (!runsOn) {
            seekStream(target)
            mutableEvents.tryEmit(PlayerEvent.Seek((target * 1000).toLong()))
        }
        publishNowPlaying()
        loadMoreIfNeeded()
        // The timer ends with the song that was playing, as in load.
        if (sleepTimer.pauseWhenSongEnd.value) sleepTimer.notifySongTransition() else if (!mutableState.value.isPlaying) local { resume() }
    }

    /** Ends the song inside a video that has [remaining] seconds left; the ticks are half a second apart, so the last stretch is waited for. */
    private fun songEndTick(remaining: Double) {
        val state = mutableState.value
        if (!state.isPlaying || state.isLoading || remaining > SONG_END_SECONDS || songEndJob?.isActive == true) return
        val track = state.current
        songEndJob = scope.launch {
            delay((remaining / speed.coerceAtLeast(0.01f) * 1000).toLong())
            val now = mutableState.value
            // Moved or paused meanwhile: the ticks see to it again.
            if (now.current == track && now.isPlaying && !now.isLoading && now.durationSeconds - songPosition() < 0.1) advance(userInitiated = false)
        }
    }

    /** The sharpest cover there is: a video's frame at 16:9, like the app shows it, anything else as a square. */
    private suspend fun loadArtwork(track: PlayerTrack) {
        artwork = artworkFor(track, track.hasFrameArtwork && (mutableState.value.knownVideo[track.streamId] ?: track.isVideo)) ?: return
        publishNowPlaying()
    }

    /** The lock screen artwork for [track]; [frame] crops it to a video's 16:9 frame. */
    internal suspend fun artworkFor(track: PlayerTrack, frame: Boolean): MPMediaItemArtwork? {
        val url = track.artworkUrl ?: return null
        // A video's larger frames may not exist; the URL the track came with always does.
        val candidates = higherResThumbnailCandidates(url) + url.resize(LOCK_SCREEN_ARTWORK_PIXELS, LOCK_SCREEN_ARTWORK_PIXELS)
        val image =
            candidates.firstNotNullOfOrNull { candidate ->
                try {
                    UIImage.imageWithData(fetch(candidate))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    null
                }
            }?.let { centreCrop(it, if (frame) 16.0 / 9.0 else 1.0) } ?: return null
        return MPMediaItemArtwork(boundsSize = image.size) { _ -> image }
    }

    /**
     * [image] cut to its centre at [aspect] (width / height) when wider than tall. A 4:3 video frame holds a
     * 16:9 picture between bars, so the cut is never taller than that picture.
     */
    private fun centreCrop(image: UIImage, aspect: Double): UIImage {
        val source = image.CGImage ?: return image
        val width = CGImageGetWidth(source).toDouble()
        val height = CGImageGetHeight(source).toDouble()
        if (width <= height) return image
        val h = minOf(height, width * 9 / 16, width / aspect)
        val w = h * aspect
        val cropped = CGImageCreateWithImageInRect(source, CGRectMake((width - w) / 2, (height - h) / 2, w, h)) ?: return image
        return UIImage.imageWithCGImage(cropped).also { CGImageRelease(cropped) }
    }

    private class PreparedTrack(val track: PlayerTrack, val item: AVPlayerItem, val streamClient: String?)

    /** The id of the track the idle player was asked to open; it stays after a failure, so that this is not asked again on every tick. */
    private var preparingFor: String? = null
    private var prepareJob: Job? = null
    private var prepared: PreparedTrack? = null

    /** The player still sounding the end of the track that was left, while a crossfade runs. */
    private var fadingPlayer: AVQueuePlayer? = null
    private var crossfadeJob: Job? = null

    /**
     * The track the current one fades into when it ends by itself, or null for a plain transition.
     * Android's rules: the track is longer than the fade, something follows it (itself with
     * repeat-one), no end-of-song sleep timer waits, and with the gapless setting on it and the next
     * track of the queue are not from the same album.
     */
    private fun crossfadeTarget(state: PlayerState, fadeSeconds: Double): PlayerTrack? {
        if (!setting(CrossfadeEnabledKey, false) || fadeSeconds <= 0 || state.durationSeconds <= fadeSeconds) return null
        if (state.isLoading || sleepTimer.pauseWhenSongEnd.value) return null
        val current = state.current ?: return null
        val next =
            state.nextIndex(userInitiated = false)?.let(state.queue::getOrNull)
                ?: state.autoplayQueue.firstOrNull()?.takeIf { state.autoplay }
                ?: return null
        // The songs of a video flow into each other as they are.
        if (current.isInVideo && next.streamId == current.streamId) return null
        // Android's gapless check looks at the track behind this one in the queue, also with repeat-one.
        val following = if (state.repeatMode == RepeatMode.ONE) state.queue.getOrNull(state.index + 1) else next
        if (setting(CrossfadeGaplessKey, true) && current.album != null && current.album == following?.album) return null
        return next
    }

    /** Called as the current track's position moves: opens the next track near the end and starts the crossfade when its time has come. */
    private fun crossfadeTick() {
        if (crossfadeJob?.isActive == true) return
        val state = mutableState.value
        val fadeSeconds = setting(CrossfadeDurationKey, 5f).toDouble()
        val remaining = state.durationSeconds - state.positionSeconds
        val next = if (remaining <= fadeSeconds + CROSSFADE_PREPARE_SECONDS) crossfadeTarget(state, fadeSeconds) else null
        if (next == null) return discardPrepared()
        if (preparingFor != next.id) return prepare(next)
        val ready = prepared ?: return
        if (!state.isPlaying || remaining > fadeSeconds || remaining < CROSSFADE_MIN_SECONDS) return
        // A track that has not opened in time, or cannot be opened, starts the plain way when this one has ended.
        if (ready.item.status == AVPlayerItemStatusReadyToPlay) startCrossfade(ready, remaining)
    }

    private fun prepare(track: PlayerTrack) {
        discardPrepared()
        preparingFor = track.id
        prepareJob = scope.launch {
            try {
                val (asset, client) = streamAsset(track)
                val item = AVPlayerItem.playerItemWithAsset(asset)
                IosEqualizer.process(item)
                // A paused player still opens and buffers its item.
                idlePlayer.replaceCurrentItemWithPlayerItem(item)
                if (track.isInVideo) idlePlayer.seekToTime(seconds(track.startSeconds.toDouble()), toleranceBefore = seconds(0.0), toleranceAfter = seconds(0.5))
                prepared = PreparedTrack(track, item, client)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.w("Could not prepare ${track.id} for the crossfade", e, TAG)
            }
        }
    }

    private fun discardPrepared() {
        if (preparingFor == null) return
        preparingFor = null
        prepareJob?.cancel()
        prepareJob = null
        if (prepared != null) {
            prepared = null
            idlePlayer.replaceCurrentItemWithPlayerItem(null)
        }
    }

    /**
     * Makes [next] the current track while the one before plays out its last [remainingSeconds]
     * underneath: the players swap roles, so that the state, Now Playing and the remote commands
     * follow the track that fades in, as on Android.
     */
    private fun startCrossfade(next: PreparedTrack, remainingSeconds: Double) {
        val before = mutableState.value
        val target =
            before.nextIndex(userInitiated = false) ?: run {
                mutate { it.withAutoplayAppended() }
                before.index + 1
            }
        prepared = null
        preparingFor = null
        fadeJob?.cancel()
        loadJob?.cancel()
        finishListen()

        val outgoing = player
        val outgoingVolume = outgoing.volume
        fadingPlayer = outgoing
        player = idlePlayer
        activeItem = next.item
        openStream = next.track.streamId
        songEndJob?.cancel()
        crossfadeGain = 0f
        player.volume = 0f
        artwork = null
        streamClient.value = next.streamClient
        failedInARow = 0
        retriedFailureOf = null
        if (next.item.asset.isOpusFile) IosOpusStream.opened(next.track.streamId, ok = true)
        discontinuities++
        mutate(TransitionReason.AUTO) {
            it.copy(
                index = target,
                isLoading = false,
                isPlaying = true,
                positionSeconds = 0.0,
                durationSeconds = durationOf(next.item, next.track),
                error = null,
            )
        }
        if (target == before.index) {
            mutableEvents.tryEmit(PlayerEvent.MediaItemTransition(next.track.toMediaMetadata(), TransitionReason.REPEAT))
            scrobble(mutableState.value)
        }
        runPlayer()
        publishNowPlaying()
        loadMoreIfNeeded()
        loadJob = scope.launch { loadArtwork(next.track) }
        crossfadeJob = scope.launch {
            val fadeMillis = remainingSeconds * 1000 / speed.coerceAtLeast(0.01f)
            val started = TimeSource.Monotonic.markNow()
            do {
                val progress = (started.elapsedNow().inWholeMilliseconds / fadeMillis).coerceIn(0.0, 1.0).toFloat()
                // Android's curves.
                val fadeOut = (1f - progress) * (1f - progress)
                crossfadeGain = 1f - fadeOut
                player.volume = outputVolume
                outgoing.volume = outgoingVolume * fadeOut
                delay(CROSSFADE_STEP_MILLIS)
            } while (progress < 1f)
            endCrossfade()
        }
    }

    /** Silences the track that was fading out and gives the current one its full level; without a crossfade it does nothing. */
    private fun endCrossfade() {
        val outgoing = fadingPlayer ?: return
        fadingPlayer = null
        crossfadeJob?.cancel()
        crossfadeJob = null
        outgoing.pause()
        outgoing.replaceCurrentItemWithPlayerItem(null)
        crossfadeGain = 1f
        if (fadeJob?.isActive != true) player.volume = outputVolume
    }

    /** Puts [asset] into the player and starts it at the pending position; returns once the item has opened. */
    private suspend fun open(asset: AVURLAsset): AVPlayerItem {
        val item = AVPlayerItem.playerItemWithAsset(asset)
        IosEqualizer.process(item)
        activeItem = item
        player.replaceCurrentItemWithPlayerItem(item)
        val start = pendingStartSeconds + (mutableState.value.current?.startSeconds ?: 0)
        if (start > 0) seekStream(start)
        if (playWhenLoaded) startPlayer()
        // A stream that cannot be opened only shows in the item's status, never as a notification.
        while (item.status == AVPlayerItemStatusUnknown) delay(100)
        if (item.status == AVPlayerItemStatusFailed) throw ItemFailedException(item.error?.localizedDescription ?: "Playback failed")
        // A play() sent before the item opened can be dropped: ask again now that it is ready.
        if (playWhenLoaded && player.rate == 0f && sessionRetryJob?.isActive != true) startPlayer()
        return item
    }

    private class ItemFailedException(message: String) : Exception(message)

    /** A CAF on disk, rewrapped by [IosOpusStream]: unlike a stream URL, it does not expire. */
    private val AVAsset?.isOpusFile: Boolean
        get() = (this as? AVURLAsset)?.URL?.let { it.scheme == "file" && it.path?.endsWith(".caf") == true } == true

    /** The files the players hold: the current track, the one fading out or the one prepared. */
    private fun filesInUse(): Set<String> = players.mapNotNullTo(mutableSetOf<String>()) { (it.currentItem?.asset as? AVURLAsset)?.URL?.path }

    /** Near the end of the queue: appends the source's next page, or without one looks up similar songs for autoplay. */
    private fun loadMoreIfNeeded() {
        val current = mutableState.value
        if (pageJob?.isActive == true || current.upcoming.size > 5) return
        if (setting(DisableLoadMoreWhenRepeatAllKey, false) && current.repeatMode == RepeatMode.ALL) return
        val source = sourceQueue
        if (source?.hasNextPage() == true) {
            pageJob = scope.launch {
                try {
                    val tracks = source.nextPage().visible().map { it.toPlayerTrack() }
                    mutate { it.withAdded(tracks) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Logger.w("Could not load more of the queue", e, TAG)
                }
            }
            return
        }
        if (!current.autoplay || current.autoplayQueue.isNotEmpty()) return
        val seed = current.queue.lastOrNull()?.streamId?.takeIf { it != autoplaySeed } ?: return
        autoplaySeed = seed
        pageJob = scope.launch {
            val similar =
                withContext(ioDispatcher) { YouTube.next(WatchEndpoint(videoId = seed)).getOrNull() }
                    ?.items.orEmpty().map { it.toMediaMetadata() }.visible().map { it.toPlayerTrack() }
            mutate { state ->
                val queued = state.queue.mapTo(HashSet()) { it.streamId }
                state.copy(autoplayQueue = similar.filter { it.id !in queued })
            }
        }
    }

    /** Every state change goes through here, so that the events and the saved queue follow it. */
    private fun mutate(reason: TransitionReason = TransitionReason.PLAYLIST_CHANGED, change: (PlayerState) -> PlayerState) {
        var old: PlayerState
        var new: PlayerState
        do {
            old = mutableState.value
            new = change(old)
        } while (!mutableState.compareAndSet(old, new))
        if (old.playWhenReady != new.playWhenReady) mutableEvents.tryEmit(PlayerEvent.PlayWhenReadyChanged(new.playWhenReady))
        if (new.playWhenReady && !old.playWhenReady) startAutomaticSleepTimer()
        if (old.playbackState != new.playbackState) mutableEvents.tryEmit(PlayerEvent.PlaybackStateChanged(new.playbackState))
        val queueChanged = old.queue != new.queue
        if (queueChanged) mutableEvents.tryEmit(PlayerEvent.TimelineChanged)
        val trackChanged = old.index != new.index || old.current != new.current
        // For those who know whole videos only, going on to another song of one is no new track.
        val sameVideo = (old.current?.isInVideo == true || new.current?.isInVideo == true) && old.current?.streamId == new.current?.streamId
        if (trackChanged && !sameVideo) mutableEvents.tryEmit(PlayerEvent.MediaItemTransition(new.current?.let(::videoOf)?.toMediaMetadata(), reason))
        val settingsChanged = old.shuffle != new.shuffle || old.repeatMode != new.repeatMode || old.autoplayQueue != new.autoplayQueue
        if (queueChanged || trackChanged || settingsChanged || (old.isPlaying && !new.isPlaying)) scheduleSave()
        if (old.repeatMode != new.repeatMode) storeSetting(RepeatModeKey, new.repeatMode.persisted)
        if (old.shuffle != new.shuffle && setting(RememberShuffleAndRepeatKey, true)) storeSetting(ShuffleModeKey, new.shuffle)
        playTime.update(new.current?.id, new.isPlaying, nowMs)
        // Queue edits move the index under the playing track; that is not a new listen.
        val songChanged = old.current != new.current
        if (songChanged) scrobbler.onSongStop()
        if (songChanged || old.isPlaying != new.isPlaying) scrobble(new)
    }

    private fun finishListen() {
        playTime.finish(nowMs)
        scrobbler.onSongStop()
    }

    /**
     * Tells the Last.fm scrobbler that [state]'s track started, went on or paused, as Android's player
     * listener does. A repeat of the same track changes nothing in the state, so its callers say so themselves.
     */
    private fun scrobble(state: PlayerState) {
        val signedIn = LastFM.isInitialized() && !LastFM.sessionKey.isNullOrEmpty()
        if (!signedIn || !setting(EnableLastFMScrobblingKey, false)) return
        // A song whose tracklist names no artist is not known well enough.
        if (state.current?.let { it.isInVideo && performerOf(it) == null } == true) return
        scrobbler.minSongDuration = setting(ScrobbleMinSongDurationKey, LastFM.DEFAULT_SCROBBLE_MIN_SONG_DURATION)
        scrobbler.scrobbleDelayPercent = setting(ScrobbleDelayPercentKey, LastFM.DEFAULT_SCROBBLE_DELAY_PERCENT)
        scrobbler.scrobbleDelaySeconds = setting(ScrobbleDelaySecondsKey, LastFM.DEFAULT_SCROBBLE_DELAY_SECONDS)
        scrobbler.useNowPlaying = setting(LastFMUseNowPlaying, false)
        scrobbler.onPlayerStateChanged(
            state.isPlaying,
            state.current?.toMediaMetadata(),
            state.durationSeconds.takeIf { it > 0 }?.let { (it * 1000).toLong() },
        )
    }

    /** Starts the sleep timer when playback begins inside the hours the automatic timer is set for, as on Android. */
    private fun startAutomaticSleepTimer() {
        if (!setting(SleepTimerEnabledKey, false) || sleepTimer.isActive) return
        val calendar = NSCalendar.currentCalendar
        val now =
            calendar.components(
                NSCalendarUnitWeekday or NSCalendarUnitHour or NSCalendarUnitMinute or NSCalendarUnitSecond,
                fromDate = NSDate(),
            )
        val minutes =
            shouldAutoStartSleepTimer(
                AutoSleepTimerSettings(
                    repeat = setting(SleepTimerRepeatKey, "daily"),
                    startTime = setting(SleepTimerStartTimeKey, "09:00"),
                    endTime = setting(SleepTimerEndTimeKey, "23:00"),
                    defaultMinutes = setting(SleepTimerDefaultKey, 30f).roundToInt(),
                    customDays = setting(SleepTimerCustomDaysKey, "0,1,2,3,4"),
                    dayTimes = setting(SleepTimerDayTimesKey, ""),
                ),
                nowNanoOfDay = ((now.hour * 60 + now.minute) * 60 + now.second) * 1_000_000_000L,
                // NSCalendar counts from Sunday = 1, the timer from Monday = 0.
                dayIndex = ((now.weekday + 5) % 7).toInt(),
            ) ?: return
        sleepTimer.start(minutes, stopAfterCurrentSong = false, fadeOut = false)
    }

    /** What Android does when the playback statistics of a track are ready. */
    private fun recordListen(mediaId: String, playedMs: Long) {
        if (playedMs < (setting(HistoryDuration, 30f) * 1000).toLong() || setting(PauseListenHistoryKey, false)) return
        // No stream leaves a row for a song inside a video.
        val song = mutableState.value.queue.find { it.id == mediaId && it.isInVideo }?.toMediaMetadata()
        database.value?.query {
            try {
                song?.let { insert(it) }
                incrementTotalPlayTime(mediaId, playedMs)
                insert(Event(songId = mediaId, timestamp = nowLocalDateTime(), playTime = playedMs))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // The event refers to the song row, which is missing when the stream never resolved.
                Logger.w("Could not record the listen of $mediaId", e, TAG)
            }
        }
    }

    /**
     * Adds [videoId] to the account's watch history.
     *
     * ponytail: one attempt; Android repeats a failed one when the track ends.
     */
    private fun registerPlayback(mediaId: String) {
        val videoId = youTubeId(mediaId)
        // A video counts once, not with each of its songs.
        val goesOn = isSongInVideo(mediaId) && videoId == registeredVideo
        registeredVideo = videoId
        if (goesOn) return
        if (setting(PauseListenHistoryKey, false) || YouTube.cookie.isNullOrBlank()) return
        val account = Triple(YouTube.cookie, YouTube.dataSyncId, YouTube.authUser)
        val nonce = generateClientPlaybackNonce()
        scope.launch(ioDispatcher) {
            YouTube.registerPlayback(videoId, nonce) {
                !setting(PauseListenHistoryKey, false) && account == Triple(YouTube.cookie, YouTube.dataSyncId, YouTube.authUser)
            }.onFailure { Logger.w("Could not register the playback of $videoId", it, TAG) }
        }
    }

    private var registeredVideo: String? = null

    private fun scheduleSave() {
        savedAtMs = nowMs
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(500)
            val snapshot = mutableState.value
            val title = queueTitle.value
            val volume = volume.value
            val persistent = setting(PersistentQueueKey, true)
            withContext(ioDispatcher) {
                try {
                    if (snapshot.current == null || !persistent) store.clear() else save(snapshot, title, volume)
                } catch (e: Throwable) {
                    Logger.w("Could not save the queue", e, TAG)
                }
            }
        }
    }

    private fun save(snapshot: PlayerState, title: String?, volume: Float) {
        val unshuffled = snapshot.withShuffle(false)
        val positionMs = (snapshot.positionSeconds * 1000).toLong()
        store.saveQueue(PersistQueue(title, unshuffled.queue.map { it.toMediaMetadata() }, unshuffled.index, positionMs))
        store.saveAutomix(PersistQueue(null, snapshot.autoplayQueue.map { it.toMediaMetadata() }, 0, 0))
        store.savePlayerState(
            PersistPlayerState(
                playWhenReady = false,
                repeatMode = snapshot.repeatMode.persisted,
                shuffleModeEnabled = snapshot.shuffle,
                volume = volume,
                currentPosition = positionMs,
                currentMediaItemIndex = unshuffled.index,
                playbackState = snapshot.playbackState.persisted,
            ),
        )
    }

    private fun restore() {
        try {
            if (!setting(PersistentQueueKey, true)) return store.clear()
            val saved = store.loadQueue()?.takeIf { it.items.isNotEmpty() } ?: return
            val tracks = saved.items.map { it.toPlayerTrack() }
            val index = saved.mediaItemIndex.coerceIn(tracks.indices)
            val initial = mutableState.value
            val restored =
                PlayerState(
                    queue = tracks,
                    index = index,
                    positionSeconds = saved.position / 1000.0,
                    durationSeconds = tracks[index].durationSeconds,
                    repeatMode = initial.repeatMode,
                    autoplay = initial.autoplay,
                    autoplayQueue = store.loadAutomix()?.items.orEmpty().map { it.toPlayerTrack() },
                )
            mutableState.value = if (initial.shuffle) restored.withShuffle(true) else restored
            queueTitle.value = saved.title
            pendingStartSeconds = saved.position / 1000.0
        } catch (e: Throwable) {
            Logger.w("Could not restore the queue", e, TAG)
        }
    }

    /** The asset of the current track; its client is the one the player reports. */
    private suspend fun announcedStreamAsset(track: PlayerTrack): AVURLAsset {
        val (asset, client) = streamAsset(track)
        streamClient.value = client
        return asset
    }

    /** The asset to play [track] from, with the name of the client its stream was resolved with. */
    private suspend fun streamAsset(wanted: PlayerTrack): Pair<AVURLAsset, String?> {
        val track = videoOf(wanted)
        // The row is only trusted when it says video: an untyped first play leaves it unset.
        if (!track.isVideo && database.value?.getSongById(track.id)?.song?.isVideo == true) knowVideo(track, true)
        downloadedFile(track.id)?.let { return AVURLAsset.URLAssetWithURL(it, options = null) to null }
        val caches = setting(EnableSongCacheKey, true)
        if (caches) IosSongCache.file(track.id)?.let { return AVURLAsset.URLAssetWithURL(it, options = null) to null }
        // Ahead of the stream cache, which holds the AAC played while this download took too long.
        IosOpusStream.temporaryFile(track.id)?.let { return AVURLAsset.URLAssetWithURL(NSURL.fileURLWithPath(it), options = null) to null }
        val stream =
            streamResolver.cache[track.id] ?: run {
                val generation = streamResolver.cache.generation(track.id)
                val metered = connectivity?.isMetered == true
                val quality = settings.value[AudioQualityKey].toEnum(AudioQuality.AUTO)
                val megabytes = setting(MaxSongCacheSizeKey, 1024)
                val maxBytes = megabytes.takeIf { it >= 0 }?.let { it * 1024L * 1024L }
                // Opus (itag 251) unless the setting means the lowest bitrate; AUTO may still answer with AAC, which is used as is.
                var aac: InnerTubeXPlayer.PlaybackData? = null
                if (IosOpusStream.allowed(track.id) && quality.toInnerTubeX(metered) != InnerTubeXAudioQuality.LOW) {
                    val auto = streamResolver.resolve(track.id, quality, isMetered = metered, innerTubeQuality = InnerTubeXAudioQuality.AUTO).getOrNull()
                    if (auto != null && auto.isWebmOpus()) {
                        record(track, auto)
                        resolvedIsVideo(auto.videoDetails?.musicVideoType)?.let { knowVideo(track, it) }
                        try {
                            // Not withTimeout: its exception is a cancellation, which would be rethrown. The download goes on for the next play.
                            val path = withTimeoutOrNull(OPUS_WAIT_MILLIS) { IosOpusStream.fetch(track.id, auto, caches, maxBytes, ::filesInUse) }
                            if (path != null) return AVURLAsset.URLAssetWithURL(NSURL.fileURLWithPath(path), options = null) to auto.streamClient
                            Logger.w("Opus of ${track.id} is taking long, playing AAC", tag = TAG)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            Logger.w("Opus rewrap of ${track.id} failed, playing AAC", e, TAG)
                            // Only a stream it cannot rewrap; the network may do better next time.
                            if (e is IllegalArgumentException) IosOpusStream.reject(track.id)
                        }
                    } else {
                        // Never a WebM stream: cache[id] URLs go straight to AVPlayer and store() writes .m4a.
                        aac = auto?.takeIf { !it.format.mimeType.startsWith("audio/webm") }
                    }
                }
                val playback = aac ?: streamResolver.resolve(track.id, quality, isMetered = metered).getOrThrow()
                record(track, playback)
                resolvedIsVideo(playback.videoDetails?.musicVideoType)?.let { knowVideo(track, it) }
                // Storing a song fetches it a second time, which is kept off mobile data.
                // Not while the Opus that took too long still downloads: it is cached when it is done.
                if (caches && !metered && !IosOpusStream.downloading(track.id)) IosSongCache.store(track.id, playback, maxBytes)
                streamResolver.remember(track.id, playback, generation)
            }
        val url = requireNotNull(NSURL.URLWithString(stream.url)) { "Invalid stream URL" }
        val asset = AVURLAsset.URLAssetWithURL(url, options = mapOf<Any?, Any?>("AVURLAssetHTTPHeaderFieldsKey" to stream.requestHeaders))
        return asset to stream.clientName
    }

    private fun knowVideo(track: PlayerTrack, isVideo: Boolean) {
        if (track.metadata?.isEpisode != true) mutate { it.copy(knownVideo = it.knownVideo + (track.id to isVideo)) }
    }

    /** Leaves the song row and the stream's format in the library, as Android does when it resolves a stream. */
    private fun record(track: PlayerTrack, playback: InnerTubeXPlayer.PlaybackData) {
        val database = database.value ?: return
        database.query {
            try {
                songRow.withLock {
                    // The queue's entry of the song, which may have been given its artists since the load began.
                    val queued = mutableState.value.queue.find { it.id == track.id } ?: track
                    // A track queued without its metadata carries 0 for an unknown duration; the library uses -1.
                    val metadata = queued.toMediaMetadata().let { if (it.duration <= 0) it.copy(duration = -1) else it }
                    recordResolvedSong(
                        this,
                        metadata,
                        playback.videoDetails?.lengthSeconds?.toIntOrNull(),
                        playback.videoDetails?.musicVideoType,
                    )
                }
                playback.format.contentLength?.let { upsert(playback.toFormatEntity(track.id, it)) }
                recordRelatedSongs(this, track.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.w("Could not store ${track.id}", e, TAG)
            }
        }
    }

    private suspend fun fetch(url: String): NSData =
        suspendCancellableCoroutine { continuation ->
            val task =
                NSURLSession.sharedSession.dataTaskWithURL(requireNotNull(NSURL.URLWithString(url)) { "Invalid URL" }) { data, response, error ->
                    // A missing video frame still comes with a placeholder picture.
                    val status = (response as? NSHTTPURLResponse)?.statusCode ?: 200L
                    if (data != null && status in 200L..299L) {
                        continuation.resume(data)
                    } else {
                        continuation.resumeWithException(IllegalStateException(error?.localizedDescription ?: "No data ($status)"))
                    }
                }
            continuation.invokeOnCancellation { task.cancel() }
            task.resume()
        }

    /** The lock screen shows this device's player again; [IosConnectRemote] keeps it while playing on another device. */
    internal fun publishNowPlaying() {
        if (IosConnectRemote.target != null) return
        val state = mutableState.value
        val track = state.current
        MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo =
            track?.let {
                mapOf<Any?, Any?>(
                    MPMediaItemPropertyTitle to it.title,
                    MPMediaItemPropertyArtist to it.artist.orEmpty(),
                    MPMediaItemPropertyAlbumTitle to it.album.orEmpty(),
                    MPMediaItemPropertyPlaybackDuration to state.durationSeconds,
                    MPNowPlayingInfoPropertyElapsedPlaybackTime to state.positionSeconds,
                    MPNowPlayingInfoPropertyPlaybackRate to if (state.isPlaying) speed.toDouble() else 0.0,
                ) + listOfNotNull(artwork?.let { art -> MPMediaItemPropertyArtwork to art })
            }
    }

    private fun seconds(value: Double): CValue<CMTime> = CMTimeMakeWithSeconds(value, preferredTimescale = 600)

    /**
     * The length of [item]. AVPlayer reads YouTube's AAC files as twice their length and plays silence
     * for the second half, so an item far longer than its track counts as the track's own length; the
     * time observer ends it there (items given a forwardPlaybackEndTime instead stayed silent).
     */
    private fun durationOf(item: AVPlayerItem, track: PlayerTrack?): Double {
        val reported = secondsOf(item.duration)
        val known = track?.durationSeconds ?: 0.0
        if (track?.isInVideo == true) return known
        return if (known <= 0 || reported < known * 1.5) reported else known
    }

    /** Unknown durations (still loading, live) come back as NaN. */
    private fun secondsOf(time: CValue<CMTime>): Double = CMTimeGetSeconds(time).takeIf { it.isFinite() } ?: 0.0

    private object NoTokenProvider : TokenProvider {
        override suspend fun getPoToken(videoId: String, visitorData: String, cookie: String?): PoTokenResult? = null
    }
}
