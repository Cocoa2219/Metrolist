/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import co.touchlab.kermit.Logger
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.music.connect.ConnectPlayback
import com.metrolist.music.connect.isRemotePlayable
import com.metrolist.music.connect.proto.DeviceState
import com.metrolist.music.connect.toMediaMetadata
import com.metrolist.music.connect.toMode
import com.metrolist.music.connect.toTrack
import com.metrolist.music.playback.queues.Queue
import com.metrolist.music.playback.queues.YouTubeQueue
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import platform.AVFAudio.AVAudioPlayer
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.setActive
import platform.Foundation.NSData
import platform.Foundation.create
import platform.MediaPlayer.MPMediaItemArtwork
import platform.MediaPlayer.MPMediaItemPropertyAlbumTitle
import platform.MediaPlayer.MPMediaItemPropertyArtwork
import platform.MediaPlayer.MPMediaItemPropertyArtist
import platform.MediaPlayer.MPMediaItemPropertyPlaybackDuration
import platform.MediaPlayer.MPMediaItemPropertyTitle
import platform.MediaPlayer.MPNowPlayingInfoCenter
import platform.MediaPlayer.MPNowPlayingInfoPropertyElapsedPlaybackTime
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackRate
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * While this device plays on another Connect device: what [IosPlayer.state] shows in place of this
 * device's player, the commands sent to that device, and the lock screen for it. Inaudible audio
 * keeps the app running meanwhile, as iOS suspends an app in the background that plays nothing, and
 * with it the Connect link and the lock screen controls.
 */
internal object IosConnectRemote {
    private const val TAG = "IosConnectRemote"
    private const val TICK_MILLIS = 500L

    /** How long a command's effect is shown before the device has reported back. */
    private const val PENDING_MILLIS = 2_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var playback: ConnectPlayback? = null

    private val mutableState = MutableStateFlow<PlayerState?>(null)

    /** The device played on, as [PlayerState]; null while this device plays itself. */
    val state: StateFlow<PlayerState?> = mutableState.asStateFlow()

    val target: String? get() = playback?.target?.value

    // Commands show at once and hold until the device answers, so the button does not flick back meanwhile.
    private var pendingPlaying: Pair<Boolean, TimeMark>? = null
    private var pendingPositionMs: Pair<Long, TimeMark>? = null
    private var pendingShuffle: Pair<Boolean, TimeMark>? = null
    private var pendingRepeat: Pair<RepeatMode, TimeMark>? = null

    fun attach(playback: ConnectPlayback) {
        this.playback = playback
        scope.launch {
            combine(playback.target, playback.remoteStates) { target, states -> target?.let { it to states[it] } }
                .distinctUntilChanged()
                .collectLatest { shown ->
                    if (shown == null) {
                        mutableState.value = null
                        keepAlive(false)
                        IosPlayer.publishNowPlaying()
                        return@collectLatest
                    }
                    // A new report from the device answers the commands sent before it.
                    pendingPlaying = null
                    pendingPositionMs = null
                    pendingShuffle = null
                    pendingRepeat = null
                    keepAlive(true)
                    // Twice a second while it plays, as the local player ticks.
                    do {
                        mutableState.value = shown.second.toPlayerState()
                        publishNowPlaying()
                        delay(TICK_MILLIS)
                    } while (mutableState.value?.isPlaying == true)
                }
        }
    }

    private fun DeviceState?.toPlayerState(): PlayerState {
        val state = this ?: return PlayerState(autoplay = false)
        val tracks = state.queue.ifEmpty { listOfNotNull(state.track) }.map { it.toMediaMetadata().toPlayerTrack() }
        val playing = pendingPlaying?.takeIf { it.second.elapsedNow().inWholeMilliseconds < PENDING_MILLIS }?.first ?: state.playing
        val positionMs =
            pendingPositionMs?.takeIf { it.second.elapsedNow().inWholeMilliseconds < PENDING_MILLIS }?.let { (at, since) ->
                at + if (playing) since.elapsedNow().inWholeMilliseconds else 0L
            } ?: ConnectPlayback.interpolatedPosition(state)
        return PlayerState(
            queue = tracks,
            index = if (tracks.isEmpty()) -1 else 0,
            isPlaying = playing && tracks.isNotEmpty(),
            positionSeconds = positionMs / 1000.0,
            durationSeconds = (state.track?.duration_ms ?: 0L) / 1000.0,
            autoplay = false,
            shuffle = pendingShuffle?.takeIf { it.second.elapsedNow().inWholeMilliseconds < PENDING_MILLIS }?.first ?: state.shuffle,
            repeatMode = pendingRepeat?.takeIf { it.second.elapsedNow().inWholeMilliseconds < PENDING_MILLIS }?.first ?: state.repeat.toMode(),
        )
    }

    /** Runs [command] for the device played on; false when this device plays itself. */
    private inline fun send(command: ConnectPlayback.(String) -> Unit): Boolean {
        val playback = playback ?: return false
        val target = playback.target.value ?: return false
        playback.command(target)
        return true
    }

    private fun show(change: (PlayerState) -> PlayerState) {
        mutableState.value = mutableState.value?.let(change)
        publishNowPlaying()
    }

    fun setPlaying(playing: Boolean) =
        send { if (playing) play(it) else pause(it) }.also {
            if (!it) return@also
            pendingPlaying = playing to TimeSource.Monotonic.markNow()
            show { state -> state.copy(isPlaying = playing && state.current != null) }
        }

    fun setShuffle(shuffle: Boolean) =
        send { setShuffle(it, shuffle) }.also {
            if (!it) return@also
            pendingShuffle = shuffle to TimeSource.Monotonic.markNow()
            show { state -> state.copy(shuffle = shuffle) }
        }

    fun setRepeat(mode: RepeatMode) =
        send { setRepeat(it, mode) }.also {
            if (!it) return@also
            pendingRepeat = mode to TimeSource.Monotonic.markNow()
            show { state -> state.copy(repeatMode = mode) }
        }

    fun togglePlayPause() = setPlaying(mutableState.value?.isPlaying != true)

    fun next() = send { next(it) }

    fun previous() = send { previous(it) }

    fun seek(seconds: Double) =
        send { seek(it, (seconds * 1000).toLong().coerceAtLeast(0)) }.also {
            if (!it) return@also
            pendingPositionMs = (seconds * 1000).toLong() to TimeSource.Monotonic.markNow()
            show { state -> state.copy(positionSeconds = seconds) }
        }

    fun jumpTo(index: Int): Boolean {
        val track = playback?.let { p -> p.target.value?.let { p.remoteStates.value[it] } }?.queue?.getOrNull(index)
        return send { if (index == 0 || track == null) seek(it, 0) else skipTo(it, track) }
    }

    fun playNext(tracks: List<PlayerTrack>) = send { addToQueue(it, tracks.whole(), playNext = true) }

    fun addToQueue(tracks: List<PlayerTrack>) = send { addToQueue(it, tracks.whole(), playNext = false) }

    fun play(tracks: List<PlayerTrack>, startIndex: Int): Boolean {
        val from = tracks.drop(startIndex.coerceAtLeast(0))
        val wanted = from.whole()
        // Local files only play here.
        if (wanted.none { it.isRemotePlayable() }) return false
        return send { playQueue(it, wanted, (from.firstOrNull()?.startSeconds ?: 0) * 1000L) }
    }

    /** As the other devices know them, which play whole videos only. */
    private fun List<PlayerTrack>.whole() = map(IosPlayer::videoOf).distinctBy { it.id }.map { it.toMediaMetadata().toTrack() }

    /** Plays [queue] on the device; its first page is resolved here. False when this device plays itself. */
    fun playQueue(queue: Queue): Boolean {
        val target = target ?: return false
        scope.launch {
            val status =
                try {
                    IosPlayer.initialStatus(queue)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Logger.w("Could not load the queue for $target", e, TAG)
                    return@launch
                }
            val from = status.items.drop(status.mediaItemIndex.coerceAtLeast(0)).map { it.toPlayerTrack() }
            val tracks = from.whole()
            if (tracks.none { it.isRemotePlayable() }) {
                // Local files only play here.
                playback?.controlLocally()
                state.first { it == null }
                IosPlayer.playQueue(queue)
                return@launch
            }
            if (this@IosConnectRemote.target == target) playback?.playQueue(target, tracks, status.position + (from.firstOrNull()?.startSeconds ?: 0) * 1000L, status.title)
        }
        return true
    }

    fun startRadio(): Boolean {
        val current = mutableState.value?.current ?: return target != null
        return playQueue(YouTubeQueue(WatchEndpoint(videoId = current.id)))
    }

    /** Pauses the device played on and goes back to this one, as dismissing the mini player does. */
    fun stop(): Boolean {
        if (!setPlaying(false)) return false
        playback?.controlLocally()
        return true
    }

    private var artwork: Pair<String, MPMediaItemArtwork?>? = null
    private var artworkJob: Job? = null

    private fun publishNowPlaying() {
        val state = mutableState.value ?: return
        val track = state.current
        if (track != null && artwork?.first != track.id) {
            artwork = track.id to null
            artworkJob?.cancel()
            artworkJob =
                scope.launch {
                    val image = IosPlayer.artworkFor(track, track.hasVideoFrame)
                    if (artwork?.first == track.id) {
                        artwork = track.id to image
                        publishNowPlaying()
                    }
                }
        }
        val image = artwork?.takeIf { it.first == track?.id }?.second
        MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo =
            track?.let {
                mapOf<Any?, Any?>(
                    MPMediaItemPropertyTitle to it.title,
                    MPMediaItemPropertyArtist to it.artist.orEmpty(),
                    MPMediaItemPropertyAlbumTitle to it.album.orEmpty(),
                    MPMediaItemPropertyPlaybackDuration to state.durationSeconds,
                    MPNowPlayingInfoPropertyElapsedPlaybackTime to state.positionSeconds,
                    MPNowPlayingInfoPropertyPlaybackRate to if (state.isPlaying) 1.0 else 0.0,
                ) + listOfNotNull(image?.let { MPMediaItemPropertyArtwork to it })
            }
    }

    private var silence: AVAudioPlayer? = null

    private fun keepAlive(on: Boolean) {
        if (!on) {
            silence?.stop()
            silence = null
            return
        }
        val player = silence ?: AVAudioPlayer(data = silentWav(), error = null).also {
            it.numberOfLoops = -1
            silence = it
        }
        // A call or another app's audio stops it; every report from the device starts it again.
        if (!player.playing) {
            AVAudioSession.sharedInstance().setActive(true, null)
            player.play()
        }
    }

    /** One second of 8 kHz 16-bit mono silence, as a WAV file. */
    @OptIn(BetaInteropApi::class)
    private fun silentWav(): NSData {
        val rate = 8_000
        val dataSize = rate * 2
        val bytes = ByteArray(44 + dataSize)

        fun put(at: Int, value: Int, size: Int) {
            for (i in 0 until size) bytes[at + i] = (value shr (8 * i)).toByte()
        }

        fun tag(at: Int, text: String) = text.forEachIndexed { i, c -> bytes[at + i] = c.code.toByte() }
        tag(0, "RIFF")
        put(4, 36 + dataSize, 4)
        tag(8, "WAVE")
        tag(12, "fmt ")
        put(16, 16, 4)
        put(20, 1, 2) // PCM
        put(22, 1, 2) // mono
        put(24, rate, 4)
        put(28, rate * 2, 4)
        put(32, 2, 2)
        put(34, 16, 2)
        tag(36, "data")
        put(40, dataSize, 4)
        return bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.convert()) }
    }
}
