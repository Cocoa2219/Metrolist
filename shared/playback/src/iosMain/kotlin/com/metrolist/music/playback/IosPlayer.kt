package com.metrolist.music.playback

import co.touchlab.kermit.Logger
import com.metrolist.extraction.InnerTubeXPlayer
import com.metrolist.innertubex.extraction.PoTokenResult
import com.metrolist.innertubex.extraction.TokenProvider
import com.metrolist.music.constants.AudioQuality
import com.metrolist.music.core.PlatformContext
import kotlinx.cinterop.CValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.rate
import platform.AVFoundation.replaceCurrentItemWithPlayerItem
import platform.AVFoundation.seekToTime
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
 * ponytail: with [SampleMode] on every track is its 30-second Deezer preview, so no track plays longer
 * than that whatever the catalogue duration says; full-length audio needs live mode.
 */
object IosPlayer {
    private const val TAG = "IosPlayer"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val player = AVQueuePlayer()
    private val mutableState = MutableStateFlow(PlayerState())
    private var loadJob: Job? = null
    private var artwork: MPMediaItemArtwork? = null
    private var failedInARow = 0

    // ponytail: no stored song hints and no URL cache use yet; the iOS PlayerController step wires the database in.
    private val streamResolver = SongStreamResolver { null }

    val state: StateFlow<PlayerState> = mutableState.asStateFlow()

    init {
        InnerTubeXPlayer.initialize(PlatformContext.INSTANCE, NoTokenProvider)
        AVAudioSession.sharedInstance().setCategory(AVAudioSessionCategoryPlayback, error = null)

        player.addPeriodicTimeObserverForInterval(seconds(0.5), dispatch_get_main_queue()) { time ->
            val duration = player.currentItem?.duration?.let(::secondsOf) ?: 0.0
            mutableState.update { it.copy(positionSeconds = secondsOf(time), durationSeconds = duration) }
            publishNowPlaying()
        }
        val notifications = NSNotificationCenter.defaultCenter
        notifications.addObserverForName(AVPlayerItemDidPlayToEndTimeNotification, null, NSOperationQueue.mainQueue) { _ ->
            advance(userInitiated = false)
        }
        notifications.addObserverForName(AVPlayerItemFailedToPlayToEndTimeNotification, null, NSOperationQueue.mainQueue) { _ ->
            mutableState.update { it.copy(isPlaying = false, error = player.currentItem?.error?.localizedDescription) }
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

    /** [autoplayTracks] continue playback after the last track while autoplay is on. */
    fun play(tracks: List<PlayerTrack>, startIndex: Int, autoplayTracks: List<PlayerTrack>) {
        if (tracks.isEmpty()) return
        val old = state.value
        val fresh =
            PlayerState(
                queue = tracks,
                index = startIndex.coerceIn(tracks.indices),
                repeatMode = old.repeatMode,
                autoplay = old.autoplay,
                autoplayQueue = autoplayTracks,
                favouriteIds = old.favouriteIds,
            )
        mutableState.value = if (old.shuffle) fresh.withShuffle(true) else fresh
        failedInARow = 0
        load(state.value.index)
    }

    fun togglePlayPause() = if (state.value.isPlaying) pause() else resume()

    fun resume() {
        // The queue player drops its item when it ends, and a failed load leaves none.
        if (player.currentItem == null) {
            if (!state.value.isLoading) load(state.value.index)
            return
        }
        player.play()
        mutableState.update { it.copy(isPlaying = true) }
        publishNowPlaying()
    }

    fun pause() {
        player.pause()
        mutableState.update { it.copy(isPlaying = false) }
        publishNowPlaying()
    }

    fun next() = advance(userInitiated = true)

    fun previous() {
        val state = state.value
        // Like most players: restart the track unless it has only just begun.
        if (state.positionSeconds > 3 || state.index <= 0) seek(0.0) else load(state.index - 1)
    }

    fun seek(seconds: Double) {
        player.seekToTime(seconds(seconds))
        mutableState.update { it.copy(positionSeconds = seconds) }
    }

    fun jumpTo(index: Int) = load(index)

    fun playNext(tracks: List<PlayerTrack>) {
        if (state.value.current == null) play(tracks, 0, emptyList()) else mutableState.update { it.withPlayNext(tracks) }
    }

    fun addToQueue(tracks: List<PlayerTrack>) {
        if (state.value.current == null) play(tracks, 0, emptyList()) else mutableState.update { it.withAdded(tracks) }
    }

    /** Moves the queue entry at [from] so that it ends up at index [to]. */
    fun moveQueueItem(from: Int, to: Int) = mutableState.update { it.withMoved(from, to) }

    fun removeQueueItem(index: Int) {
        val wasCurrent = index == state.value.index
        mutableState.update { it.withRemoved(index) }
        if (!wasCurrent) return
        if (state.value.current == null) stop() else load(state.value.index)
    }

    fun clearUpcoming() = mutableState.update { it.withUpcomingCleared() }

    fun toggleShuffle() = mutableState.update { it.withShuffle(!it.shuffle) }

    fun setRepeatMode(mode: RepeatMode) = mutableState.update { it.copy(repeatMode = mode) }

    /** Off, then all, then one. */
    fun cycleRepeatMode() =
        mutableState.update { it.copy(repeatMode = RepeatMode.entries[(it.repeatMode.ordinal + 1) % RepeatMode.entries.size]) }

    fun toggleAutoplay() = mutableState.update { it.copy(autoplay = !it.autoplay) }

    /** Favourites are kept for any id (songs, albums, artists, playlists), not only queued tracks. */
    fun toggleFavourite(id: String) = mutableState.update { it.withFavouriteToggled(id) }

    fun setFavourites(ids: Set<String>) = mutableState.update { it.copy(favouriteIds = ids) }

    /** Stops playback and empties the queue; the shuffle, repeat, autoplay and favourite choices stay. */
    fun stop() {
        loadJob?.cancel()
        player.pause()
        player.replaceCurrentItemWithPlayerItem(null)
        mutableState.update {
            PlayerState(shuffle = it.shuffle, repeatMode = it.repeatMode, autoplay = it.autoplay, favouriteIds = it.favouriteIds)
        }
        publishNowPlaying()
    }

    private fun advance(userInitiated: Boolean) {
        val before = state.value
        var target = before.nextIndex(userInitiated)
        if (target == null && before.autoplay && before.autoplayQueue.isNotEmpty()) {
            mutableState.update { it.withAutoplayAppended() }
            target = before.index + 1
        }
        when {
            target == null -> pause()
            // Repeat-one: the item is already loaded.
            target == before.index && player.currentItem != null -> {
                seek(0.0)
                resume()
            }
            else -> load(target)
        }
    }

    private fun load(index: Int) {
        val track = state.value.queue.getOrNull(index) ?: return
        loadJob?.cancel()
        player.pause()
        player.replaceCurrentItemWithPlayerItem(null)
        artwork = null
        mutableState.update {
            it.copy(index = index, isLoading = true, isPlaying = false, positionSeconds = 0.0, durationSeconds = 0.0, error = null)
        }
        loadJob = scope.launch {
            try {
                val item = AVPlayerItem.playerItemWithAsset(if (SampleMode.isEnabled) previewAsset(track) else streamAsset(track))
                AVAudioSession.sharedInstance().setActive(true, error = null)
                player.replaceCurrentItemWithPlayerItem(item)
                player.play()
                // A stream that cannot be opened only shows in the item's status, never as a notification.
                while (item.status == AVPlayerItemStatusUnknown) delay(100)
                check(item.status != AVPlayerItemStatusFailed) { item.error?.localizedDescription ?: "Playback failed" }
                failedInARow = 0
                // The user may have paused while the item was still opening.
                mutableState.update { it.copy(isLoading = false, isPlaying = player.rate != 0f, durationSeconds = secondsOf(item.duration)) }
                publishNowPlaying()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.e("Could not play ${track.id}", e, TAG)
                player.replaceCurrentItemWithPlayerItem(null)
                mutableState.update { it.copy(isLoading = false, error = e.message ?: e.toString()) }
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

    private suspend fun streamAsset(track: PlayerTrack): AVURLAsset {
        val playback = streamResolver.resolve(track.id, AudioQuality.AUTO, isMetered = false).getOrThrow()
        val url = requireNotNull(NSURL.URLWithString(playback.streamUrl)) { "Invalid stream URL" }
        return AVURLAsset.URLAssetWithURL(url, options = mapOf<Any?, Any?>("AVURLAssetHTTPHeaderFieldsKey" to playback.streamHeaders))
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
