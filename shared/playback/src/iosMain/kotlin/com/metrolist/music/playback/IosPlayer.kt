package com.metrolist.music.playback

import co.touchlab.kermit.Logger
import com.metrolist.extraction.InnerTubeXPlayer
import com.metrolist.innertubex.extraction.PoTokenResult
import com.metrolist.innertubex.extraction.TokenProvider
import com.metrolist.music.constants.AudioQuality
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.ioDispatcher
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.PersistPlayerState
import com.metrolist.music.models.PersistQueue
import com.metrolist.music.playback.queues.Queue
import com.metrolist.music.playback.queues.YouTubeQueue
import com.metrolist.music.utils.NetworkConnectivityObserver
import kotlinx.cinterop.CValue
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
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.setActive
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemFailedToPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVPlayerItemStatusUnknown
import platform.AVFoundation.AVQueuePlayer
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.addPeriodicTimeObserverForInterval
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
import platform.CoreMedia.CMTime
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSData
import platform.Foundation.NSJSONSerialization
import platform.Foundation.NSNotificationCenter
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
import platform.MediaPlayer.MPRemoteCommandHandlerStatusSuccess
import platform.UIKit.UIImage
import platform.darwin.dispatch_get_main_queue

/**
 * The iOS player: an AVQueuePlayer fed with stream URLs resolved on demand.
 *
 * ponytail: plays the AAC stream (AudioQuality.MP4) because AVPlayer cannot open WebM; Opus rewrapping
 * replaces this. One item is loaded at a time (no gapless preload).
 *
 * The queue is saved to [IosQueueStore] and comes back paused on the next launch. [IosPlayerController]
 * presents this player as the shared [PlayerController].
 *
 * ponytail: with [SampleMode] on every track is its 30-second Deezer preview, so no track plays longer
 * than that whatever the catalogue duration says; full-length audio needs live mode.
 */
private const val FADE_STEPS = 10
private const val FADE_STEP_MILLIS = 25L

object IosPlayer {
    private const val TAG = "IosPlayer"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val player = AVQueuePlayer()
    private val mutableState = MutableStateFlow(PlayerState())
    private var loadJob: Job? = null
    private var artwork: MPMediaItemArtwork? = null
    private var failedInARow = 0

    /** Empty until [attach]; nothing is read from or written to it while [SampleMode] is on. */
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

    private val mutableEvents = MutableSharedFlow<PlayerEvent>(extraBufferCapacity = 64)
    internal val events: Flow<PlayerEvent> = mutableEvents
    internal val queueTitle = MutableStateFlow<String?>(null)
    internal val streamClient = MutableStateFlow<String?>(null)
    internal val volume = MutableStateFlow(1f)
    internal val isMuted = MutableStateFlow(false)
    internal var speed = 1f
        private set

    val state: StateFlow<PlayerState> = mutableState.asStateFlow()

    init {
        InnerTubeXPlayer.initialize(PlatformContext.INSTANCE, NoTokenProvider)
        AVAudioSession.sharedInstance().setCategory(AVAudioSessionCategoryPlayback, error = null)

        player.addPeriodicTimeObserverForInterval(seconds(0.5), dispatch_get_main_queue()) { time ->
            // With nothing loaded the position is the one playback will start from.
            val duration = player.currentItem?.duration?.let(::secondsOf) ?: return@addPeriodicTimeObserverForInterval
            mutate { it.copy(positionSeconds = secondsOf(time), durationSeconds = duration) }
            publishNowPlaying()
        }
        restore()
        val notifications = NSNotificationCenter.defaultCenter
        notifications.addObserverForName(AVPlayerItemDidPlayToEndTimeNotification, null, NSOperationQueue.mainQueue) { _ ->
            advance(userInitiated = false)
        }
        notifications.addObserverForName(AVPlayerItemFailedToPlayToEndTimeNotification, null, NSOperationQueue.mainQueue) { _ ->
            mutate { it.copy(isPlaying = false, error = player.currentItem?.error?.localizedDescription) }
        }

        val commands = MPRemoteCommandCenter.sharedCommandCenter()
        commands.playCommand.addTargetWithHandler { _ -> resume(); MPRemoteCommandHandlerStatusSuccess }
        commands.pauseCommand.addTargetWithHandler { _ -> pause(); MPRemoteCommandHandlerStatusSuccess }
        commands.togglePlayPauseCommand.addTargetWithHandler { _ -> togglePlayPause(); MPRemoteCommandHandlerStatusSuccess }
        commands.nextTrackCommand.addTargetWithHandler { _ -> next(); MPRemoteCommandHandlerStatusSuccess }
        commands.previousTrackCommand.addTargetWithHandler { _ -> previous(); MPRemoteCommandHandlerStatusSuccess }
        commands.changePlaybackPositionCommand.addTargetWithHandler { event ->
            (event as? MPChangePlaybackPositionCommandEvent)?.let { seek(it.positionTime) }
            MPRemoteCommandHandlerStatusSuccess
        }
    }

    /** Gives the player the library, so that live streams are resolved with the stored song and leave their song and format rows. */
    fun attach(database: MusicDatabase, connectivity: NetworkConnectivityObserver) {
        this.database.value = database
        this.connectivity = connectivity
    }

    /** [autoplayTracks] continue playback after the last track while autoplay is on. */
    fun play(tracks: List<PlayerTrack>, startIndex: Int, autoplayTracks: List<PlayerTrack>) {
        queueJob?.cancel()
        start(tracks, startIndex, autoplayTracks)
    }

    /** Plays [queue] from its first page; later pages are appended as playback gets near the end. */
    internal fun playQueue(queue: Queue) {
        queueJob?.cancel()
        queueJob = scope.launch {
            val status =
                try {
                    queue.getInitialStatus()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Logger.e("Could not load the queue", e, TAG)
                    mutate { it.copy(error = e.message ?: e.toString()) }
                    return@launch
                }
            start(status.items.map { it.toPlayerTrack() }, status.mediaItemIndex, emptyList(), status.title, queue, status.position / 1000.0)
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
    ) {
        if (tracks.isEmpty()) return
        pageJob?.cancel()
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
                    favouriteIds = old.favouriteIds,
                )
            if (old.shuffle) fresh.withShuffle(true) else fresh
        }
        failedInARow = 0
        if (playNow) {
            load(state.value.index, startSeconds = startSeconds)
        } else {
            unload()
            pendingStartSeconds = startSeconds
        }
    }

    /** Continues after the current track with the radio of that track. */
    internal fun startRadio() {
        val current = state.value.current ?: return
        if (SampleMode.isEnabled) return
        queueJob?.cancel()
        queueJob = scope.launch {
            val radio = YouTubeQueue(WatchEndpoint(videoId = current.id))
            val status =
                try {
                    radio.getInitialStatus()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Logger.w("Could not load the radio of ${current.id}", e, TAG)
                    return@launch
                }
            val tracks = status.items.filter { it.id != current.id }.map { it.toPlayerTrack() }
            if (tracks.isEmpty() || state.value.current != current) return@launch
            pageJob?.cancel()
            sourceQueue = radio
            status.title?.let { queueTitle.value = it }
            mutate { it.withUpcomingCleared().withAdded(tracks) }
        }
    }

    fun togglePlayPause() = if (state.value.isPlaying) pause() else resume()

    fun resume() {
        // The queue player drops its item when it ends, and a failed load leaves none.
        if (player.currentItem == null) {
            if (!state.value.isLoading) load(state.value.index, startSeconds = pendingStartSeconds)
            return
        }
        fadeJob?.cancel()
        // Mid fade-out the player is still running: fade back up from where it is.
        if (player.rate == 0f) player.volume = 0f
        startPlayer()
        fade(to = 1f)
        mutate { it.copy(isPlaying = true) }
        publishNowPlaying()
    }

    private var fadeJob: Job? = null

    /** Ramps the output to [to] (a share of the user's volume) in a quarter of a second, then runs [then]. */
    private fun fade(to: Float, then: () -> Unit = {}) {
        fadeJob?.cancel()
        fadeJob = scope.launch {
            val from = player.volume
            val goal = volume.value * to
            for (step in 1..FADE_STEPS) {
                player.volume = from + (goal - from) * step / FADE_STEPS
                delay(FADE_STEP_MILLIS)
            }
            then()
        }
    }

    private fun startPlayer() {
        player.play()
        // play() always starts at normal speed.
        if (speed != 1f) player.rate = speed
    }

    fun pause() {
        mutate { it.copy(isPlaying = false) }
        publishNowPlaying()
        fade(to = 0f) {
            // A skip during the fade has started the next track: leave it playing.
            if (!state.value.isPlaying) player.pause()
            player.volume = volume.value
        }
    }

    fun next() = advance(userInitiated = true)

    fun previous() {
        val state = state.value
        // Like most players: restart the track unless it has only just begun.
        if (state.positionSeconds > 3 || state.index <= 0) seek(0.0) else load(state.index - 1)
    }

    fun seek(seconds: Double) {
        if (player.currentItem == null) pendingStartSeconds = seconds else player.seekToTime(seconds(seconds))
        mutate { it.copy(positionSeconds = seconds) }
        mutableEvents.tryEmit(PlayerEvent.Seek((seconds * 1000).toLong()))
    }

    fun jumpTo(index: Int) = load(index)

    internal fun setSpeed(value: Float) {
        speed = value
        if (state.value.isPlaying) player.rate = value
        mutableEvents.tryEmit(PlayerEvent.PlaybackParametersChanged(value, 1f))
    }

    internal fun setVolume(value: Float) {
        volume.value = value.coerceIn(0f, 1f)
        player.volume = volume.value
        scheduleSave()
    }

    internal fun setMuted(muted: Boolean) {
        isMuted.value = muted
        player.muted = muted
    }

    internal fun refreshMetadata(metadata: MediaMetadata) = mutate { it.withMetadataRefreshed(metadata) }

    /** Applies a queue edit; when it leaves another track current, that one is loaded. */
    internal fun edit(change: (PlayerState) -> PlayerState) {
        val before = state.value.current
        mutate(change = change)
        val after = state.value
        when {
            after.current == before -> Unit
            after.current == null -> stop()
            else -> load(after.index)
        }
    }

    fun playNext(tracks: List<PlayerTrack>) {
        if (state.value.current == null) play(tracks, 0, emptyList()) else mutate { it.withPlayNext(tracks) }
    }

    fun addToQueue(tracks: List<PlayerTrack>) {
        if (state.value.current == null) play(tracks, 0, emptyList()) else mutate { it.withAdded(tracks) }
    }

    /** Moves the queue entry at [from] so that it ends up at index [to]. */
    fun moveQueueItem(from: Int, to: Int) = mutate { it.withMoved(from, to) }

    fun removeQueueItem(index: Int) {
        val wasCurrent = index == state.value.index
        mutate { it.withRemoved(index) }
        if (!wasCurrent) return
        if (state.value.current == null) stop() else load(state.value.index)
    }

    fun clearUpcoming() = mutate { it.withUpcomingCleared() }

    fun toggleShuffle() = mutate { it.withShuffle(!it.shuffle) }

    fun setRepeatMode(mode: RepeatMode) = mutate { it.copy(repeatMode = mode) }

    /** Off, then all, then one. */
    fun cycleRepeatMode() =
        mutate { it.copy(repeatMode = RepeatMode.entries[(it.repeatMode.ordinal + 1) % RepeatMode.entries.size]) }

    fun toggleAutoplay() = mutate { it.copy(autoplay = !it.autoplay) }

    /** Favourites are kept for any id (songs, albums, artists, playlists), not only queued tracks. */
    fun toggleFavourite(id: String) = mutate { it.withFavouriteToggled(id) }

    fun setFavourites(ids: Set<String>) = mutate { it.copy(favouriteIds = ids) }

    /** Stops playback and empties the queue; the shuffle, repeat, autoplay and favourite choices stay. */
    fun stop() {
        queueJob?.cancel()
        pageJob?.cancel()
        sourceQueue = null
        queueTitle.value = null
        unload()
        mutate {
            PlayerState(shuffle = it.shuffle, repeatMode = it.repeatMode, autoplay = it.autoplay, favouriteIds = it.favouriteIds)
        }
        publishNowPlaying()
    }

    private fun advance(userInitiated: Boolean) {
        val before = state.value
        var target = before.nextIndex(userInitiated)
        if (target == null && before.autoplay && before.autoplayQueue.isNotEmpty()) {
            mutate { it.withAutoplayAppended() }
            target = before.index + 1
        }
        when {
            target == null -> pause()
            // Repeat-one: the item is already loaded.
            target == before.index && player.currentItem != null -> {
                seek(0.0)
                resume()
                mutableEvents.tryEmit(PlayerEvent.MediaItemTransition(before.current?.toMediaMetadata(), TransitionReason.REPEAT))
            }
            else -> load(target, if (userInitiated) TransitionReason.SEEK else TransitionReason.AUTO)
        }
    }

    private fun unload() {
        loadJob?.cancel()
        player.pause()
        player.replaceCurrentItemWithPlayerItem(null)
        artwork = null
        streamClient.value = null
        pendingStartSeconds = 0.0
    }

    private fun load(index: Int, reason: TransitionReason = TransitionReason.SEEK, startSeconds: Double = 0.0) {
        val track = state.value.queue.getOrNull(index) ?: return
        unload()
        // Kept until the item is in the player, so that a seek made while it loads moves the start.
        pendingStartSeconds = startSeconds
        mutate(reason) {
            it.copy(index = index, isLoading = true, isPlaying = false, positionSeconds = startSeconds, durationSeconds = 0.0, error = null)
        }
        loadMoreIfNeeded()
        loadJob = scope.launch {
            try {
                val item =
                    if (SampleMode.isEnabled) {
                        open(previewAsset(track))
                    } else {
                        try {
                            open(streamAsset(track))
                        } catch (e: ItemFailedException) {
                            // The URL may be a cached one that has stopped working: resolve a fresh one, once.
                            Logger.w("Stream of ${track.id} did not open, resolving it again", e, TAG)
                            streamResolver.cache.invalidate(track.id)
                            // Without an item a seek made meanwhile moves the start again.
                            player.replaceCurrentItemWithPlayerItem(null)
                            open(streamAsset(track))
                        }
                    }
                pendingStartSeconds = 0.0
                failedInARow = 0
                // The user may have paused while the item was still opening.
                mutate { it.copy(isLoading = false, isPlaying = player.rate != 0f, durationSeconds = secondsOf(item.duration)) }
                publishNowPlaying()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.e("Could not play ${track.id}", e, TAG)
                player.replaceCurrentItemWithPlayerItem(null)
                mutate { it.copy(isLoading = false, error = e.message ?: e.toString()) }
                // Sample mode skips what it cannot play, but gives up after one failed pass over the queue (offline).
                if (SampleMode.isEnabled && ++failedInARow < state.value.queue.size) advance(userInitiated = true)
                return@launch
            }
            val image = track.artworkUrl?.let { url ->
                try {
                    UIImage.imageWithData(fetch(url))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    null
                }
            } ?: return@launch
            artwork = MPMediaItemArtwork(boundsSize = image.size) { _ -> image }
            publishNowPlaying()
        }
    }

    /** Puts [asset] into the player and starts it at the pending position; returns once the item has opened. */
    private suspend fun open(asset: AVURLAsset): AVPlayerItem {
        val item = AVPlayerItem.playerItemWithAsset(asset)
        AVAudioSession.sharedInstance().setActive(true, error = null)
        player.replaceCurrentItemWithPlayerItem(item)
        val start = pendingStartSeconds
        if (start > 0) player.seekToTime(seconds(start))
        startPlayer()
        // A stream that cannot be opened only shows in the item's status, never as a notification.
        while (item.status == AVPlayerItemStatusUnknown) delay(100)
        if (item.status == AVPlayerItemStatusFailed) throw ItemFailedException(item.error?.localizedDescription ?: "Playback failed")
        return item
    }

    private class ItemFailedException(message: String) : Exception(message)

    private fun loadMoreIfNeeded() {
        val source = sourceQueue ?: return
        if (pageJob?.isActive == true || state.value.upcoming.size > 5 || !source.hasNextPage()) return
        pageJob = scope.launch {
            try {
                val tracks = source.nextPage().map { it.toPlayerTrack() }
                mutate { it.withAdded(tracks) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.w("Could not load more of the queue", e, TAG)
            }
        }
    }

    /** Every state change goes through here, so that the events and the saved queue follow it. */
    private fun mutate(reason: TransitionReason = TransitionReason.PLAYLIST_CHANGED, change: (PlayerState) -> PlayerState) {
        var old: PlayerState
        var new: PlayerState
        do {
            old = state.value
            new = change(old)
        } while (!mutableState.compareAndSet(old, new))
        if (old.playWhenReady != new.playWhenReady) mutableEvents.tryEmit(PlayerEvent.PlayWhenReadyChanged(new.playWhenReady))
        if (old.playbackState != new.playbackState) mutableEvents.tryEmit(PlayerEvent.PlaybackStateChanged(new.playbackState))
        val queueChanged = old.queue != new.queue
        if (queueChanged) mutableEvents.tryEmit(PlayerEvent.TimelineChanged)
        val trackChanged = old.index != new.index || old.current != new.current
        if (trackChanged) mutableEvents.tryEmit(PlayerEvent.MediaItemTransition(new.current?.toMediaMetadata(), reason))
        val settingsChanged = old.shuffle != new.shuffle || old.repeatMode != new.repeatMode || old.autoplayQueue != new.autoplayQueue
        if (queueChanged || trackChanged || settingsChanged || (old.isPlaying && !new.isPlaying)) scheduleSave()
    }

    // ponytail: the position is saved when the queue changes or playback pauses, not while it plays;
    // an app killed mid-track comes back at the start of that track.
    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(500)
            val snapshot = state.value
            val title = queueTitle.value
            val volume = volume.value
            withContext(ioDispatcher) {
                try {
                    if (snapshot.current == null) store.clear() else save(snapshot, title, volume)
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
            val saved = store.loadQueue()?.takeIf { it.items.isNotEmpty() } ?: return
            val savedState = store.loadPlayerState()
            val tracks = saved.items.map { it.toPlayerTrack() }
            val index = saved.mediaItemIndex.coerceIn(tracks.indices)
            val restored =
                PlayerState(
                    queue = tracks,
                    index = index,
                    positionSeconds = saved.position / 1000.0,
                    durationSeconds = tracks[index].durationSeconds,
                    repeatMode = RepeatMode.entries.firstOrNull { it.persisted == savedState?.repeatMode } ?: RepeatMode.OFF,
                    autoplayQueue = store.loadAutomix()?.items.orEmpty().map { it.toPlayerTrack() },
                )
            mutableState.value = if (savedState?.shuffleModeEnabled == true) restored.withShuffle(true) else restored
            queueTitle.value = saved.title
            pendingStartSeconds = saved.position / 1000.0
            savedState?.let {
                volume.value = it.volume.coerceIn(0f, 1f)
                player.volume = volume.value
            }
        } catch (e: Throwable) {
            Logger.w("Could not restore the queue", e, TAG)
        }
    }

    private suspend fun streamAsset(track: PlayerTrack): AVURLAsset {
        val stream =
            streamResolver.cache[track.id] ?: run {
                val generation = streamResolver.cache.generation(track.id)
                val playback =
                    streamResolver.resolve(track.id, AudioQuality.AUTO, isMetered = connectivity?.isMetered == true).getOrThrow()
                record(track, playback)
                streamResolver.remember(track.id, playback, generation)
            }
        streamClient.value = stream.clientName
        val url = requireNotNull(NSURL.URLWithString(stream.url)) { "Invalid stream URL" }
        return AVURLAsset.URLAssetWithURL(url, options = mapOf<Any?, Any?>("AVURLAssetHTTPHeaderFieldsKey" to stream.requestHeaders))
    }

    /** Leaves the song row and the stream's format in the library, as Android does when it resolves a stream. */
    private fun record(track: PlayerTrack, playback: InnerTubeXPlayer.PlaybackData) {
        val database = database.value ?: return
        if (SampleMode.isEnabled) return
        // A track queued without its metadata carries 0 for an unknown duration; the library uses -1.
        val metadata = track.toMediaMetadata().let { if (it.duration <= 0) it.copy(duration = -1) else it }
        database.query {
            try {
                recordResolvedSong(this, metadata, playback.videoDetails?.lengthSeconds?.toIntOrNull())
                playback.format.contentLength?.let { upsert(playback.toFormatEntity(track.id, it)) }
                recordRelatedSongs(this, track.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.w("Could not store ${track.id}", e, TAG)
            }
        }
    }

    /** Sample track ids are "tr" plus the Deezer track id. Preview URLs carry a token that expires, so they are looked up per play. */
    private suspend fun previewAsset(track: PlayerTrack): AVURLAsset {
        val json = NSJSONSerialization.JSONObjectWithData(fetch("https://api.deezer.com/track/${track.id.removePrefix("tr")}"), 0u, null)
        val preview = ((json as? Map<*, *>)?.get("preview") as? String).orEmpty()
        val url = requireNotNull(NSURL.URLWithString(preview).takeIf { preview.isNotEmpty() }) { "No preview for ${track.id}" }
        return AVURLAsset.URLAssetWithURL(url, options = null)
    }

    private suspend fun fetch(url: String): NSData =
        suspendCancellableCoroutine { continuation ->
            val task =
                NSURLSession.sharedSession.dataTaskWithURL(requireNotNull(NSURL.URLWithString(url)) { "Invalid URL" }) { data, _, error ->
                    if (data != null) {
                        continuation.resume(data)
                    } else {
                        continuation.resumeWithException(IllegalStateException(error?.localizedDescription ?: "No data"))
                    }
                }
            continuation.invokeOnCancellation { task.cancel() }
            task.resume()
        }

    private fun publishNowPlaying() {
        val state = state.value
        val track = state.current
        MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo =
            track?.let {
                mapOf<Any?, Any?>(
                    MPMediaItemPropertyTitle to it.title,
                    MPMediaItemPropertyArtist to it.artist.orEmpty(),
                    MPMediaItemPropertyAlbumTitle to it.album.orEmpty(),
                    MPMediaItemPropertyPlaybackDuration to state.durationSeconds,
                    MPNowPlayingInfoPropertyElapsedPlaybackTime to state.positionSeconds,
                    MPNowPlayingInfoPropertyPlaybackRate to if (state.isPlaying) 1.0 else 0.0,
                ) + listOfNotNull(artwork?.let { art -> MPMediaItemPropertyArtwork to art })
            }
    }

    private fun seconds(value: Double): CValue<CMTime> = CMTimeMakeWithSeconds(value, preferredTimescale = 600)

    /** Unknown durations (still loading, live) come back as NaN. */
    private fun secondsOf(time: CValue<CMTime>): Double = CMTimeGetSeconds(time).takeIf { it.isFinite() } ?: 0.0

    private object NoTokenProvider : TokenProvider {
        override suspend fun getPoToken(videoId: String, visitorData: String, cookie: String?): PoTokenResult? = null
    }
}
