package com.metrolist.music.playback

import co.touchlab.kermit.Logger
import com.metrolist.extraction.InnerTubeXPlayer
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.PoTokenResult
import com.metrolist.innertubex.extraction.TokenProvider
import com.metrolist.music.core.PlatformContext
import kotlinx.cinterop.CValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.setActive
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemFailedToPlayToEndTimeNotification
import platform.AVFoundation.AVQueuePlayer
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.addPeriodicTimeObserverForInterval
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.AVFoundation.duration
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.replaceCurrentItemWithPlayerItem
import platform.AVFoundation.seekToTime
import platform.CoreMedia.CMTime
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.MediaPlayer.MPChangePlaybackPositionCommandEvent
import platform.MediaPlayer.MPMediaItemPropertyArtist
import platform.MediaPlayer.MPMediaItemPropertyPlaybackDuration
import platform.MediaPlayer.MPMediaItemPropertyTitle
import platform.MediaPlayer.MPNowPlayingInfoCenter
import platform.MediaPlayer.MPNowPlayingInfoPropertyElapsedPlaybackTime
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackRate
import platform.MediaPlayer.MPRemoteCommandCenter
import platform.MediaPlayer.MPRemoteCommandHandlerStatusSuccess
import platform.darwin.dispatch_get_main_queue

data class PlayerTrack(
    val id: String,
    val title: String,
    val artist: String?,
    val artworkUrl: String?,
)

data class PlayerState(
    val queue: List<PlayerTrack> = emptyList(),
    val index: Int = -1,
    val isPlaying: Boolean = false,
    val isLoading: Boolean = false,
    val positionSeconds: Double = 0.0,
    val durationSeconds: Double = 0.0,
    val error: String? = null,
) {
    val current: PlayerTrack? get() = queue.getOrNull(index)
}

/**
 * The iOS player: an AVQueuePlayer fed with stream URLs resolved on demand.
 *
 * ponytail: plays the AAC stream (AudioQuality.MP4) because AVPlayer cannot open WebM; Opus rewrapping
 * replaces this. One item is loaded at a time (no gapless preload), no artwork on the lock screen,
 * and no shuffle/repeat yet.
 */
object IosPlayer {
    private const val TAG = "IosPlayer"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val player = AVQueuePlayer()
    private val mutableState = MutableStateFlow(PlayerState())
    private var loadJob: Job? = null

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
            next()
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

    fun play(tracks: List<PlayerTrack>, startIndex: Int) {
        mutableState.update { PlayerState(queue = tracks) }
        load(startIndex)
    }

    fun togglePlayPause() = if (state.value.isPlaying) pause() else resume()

    fun resume() {
        if (player.currentItem == null) return
        player.play()
        mutableState.update { it.copy(isPlaying = true) }
        publishNowPlaying()
    }

    fun pause() {
        player.pause()
        mutableState.update { it.copy(isPlaying = false) }
        publishNowPlaying()
    }

    fun next() {
        val state = state.value
        if (state.index + 1 < state.queue.size) load(state.index + 1) else pause()
    }

    fun previous() {
        val state = state.value
        // Like most players: restart the track unless it has only just begun.
        if (state.positionSeconds > 3 || state.index <= 0) seek(0.0) else load(state.index - 1)
    }

    fun seek(seconds: Double) {
        player.seekToTime(seconds(seconds))
        mutableState.update { it.copy(positionSeconds = seconds) }
    }

    private fun load(index: Int) {
        val track = state.value.queue.getOrNull(index) ?: return
        loadJob?.cancel()
        player.pause()
        player.replaceCurrentItemWithPlayerItem(null)
        mutableState.update {
            it.copy(index = index, isLoading = true, isPlaying = false, positionSeconds = 0.0, durationSeconds = 0.0, error = null)
        }
        loadJob = scope.launch {
            try {
                val playback = InnerTubeXPlayer.playerResponseForPlayback(track.id, audioQuality = AudioQuality.MP4).getOrThrow()
                val url = requireNotNull(NSURL.URLWithString(playback.streamUrl)) { "Invalid stream URL" }
                val asset = AVURLAsset.URLAssetWithURL(
                    url,
                    options = mapOf<Any?, Any?>("AVURLAssetHTTPHeaderFieldsKey" to playback.streamHeaders),
                )
                AVAudioSession.sharedInstance().setActive(true, error = null)
                player.replaceCurrentItemWithPlayerItem(AVPlayerItem.playerItemWithAsset(asset))
                player.play()
                mutableState.update { it.copy(isLoading = false, isPlaying = true) }
                publishNowPlaying()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.e("Could not play ${track.id}", e, TAG)
                mutableState.update { it.copy(isLoading = false, error = e.message ?: e.toString()) }
            }
        }
    }

    private fun publishNowPlaying() {
        val state = state.value
        val track = state.current
        MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo =
            track?.let {
                mapOf<Any?, Any?>(
                    MPMediaItemPropertyTitle to it.title,
                    MPMediaItemPropertyArtist to it.artist.orEmpty(),
                    MPMediaItemPropertyPlaybackDuration to state.durationSeconds,
                    MPNowPlayingInfoPropertyElapsedPlaybackTime to state.positionSeconds,
                    MPNowPlayingInfoPropertyPlaybackRate to if (state.isPlaying) 1.0 else 0.0,
                )
            }
    }

    private fun seconds(value: Double): CValue<CMTime> = CMTimeMakeWithSeconds(value, preferredTimescale = 600)

    /** Unknown durations (still loading, live) come back as NaN. */
    private fun secondsOf(time: CValue<CMTime>): Double = CMTimeGetSeconds(time).takeIf { it.isFinite() } ?: 0.0

    private object NoTokenProvider : TokenProvider {
        override suspend fun getPoToken(videoId: String, visitorData: String, cookie: String?): PoTokenResult? = null
    }
}
