package com.metrolist.music.playback

import co.touchlab.kermit.Logger
import com.metrolist.music.core.localizedString
import com.metrolist.music.core.nowLocalDateTime
import com.metrolist.innertube.YouTube
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.FormatEntity
import com.metrolist.music.db.entities.LyricsEntity
import com.metrolist.music.db.entities.Song
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.models.youTubeId
import com.metrolist.music.playback.queues.Queue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import platform.MediaPlayer.MPRemoteCommandCenter
import platform.MediaPlayer.MPRemoteCommandHandlerStatusNoSuchContent
import platform.MediaPlayer.MPRemoteCommandHandlerStatusSuccess

/**
 * [IosPlayer] as the shared [PlayerController]. Call it on the main thread, like the player.
 *
 * It is always this device's own player, also while the app plays on another Connect device:
 * Connect and Listen Together drive this device through it. [playQueue] with a shuffle and
 * [startRadioSeamlessly] are the app's own and go where the app plays.
 *
 * It tells them of whole videos only, see [IosPlayer.whole]; the library is told of the songs inside them.
 *
 * ponytail: iOS has no user queue, cast, pitch or network-wait state, so those members are constant.
 */
object IosPlayerController : PlayerController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val player = IosPlayer
    private val current get() = player.whole(player.localState.value)
    private val whole: StateFlow<PlayerState> =
        player.localState.map { player.whole(it) }.stateIn(scope, SharingStarted.Eagerly, player.whole(player.localState.value))

    /** [transform] only runs when [key] changes, not on every position tick. */
    private fun <K, T> derive(key: (PlayerState) -> K, transform: (K) -> T): StateFlow<T> =
        whole.map(key).distinctUntilChanged().map(transform)
            .stateIn(scope, SharingStarted.Eagerly, transform(key(current)))

    private fun <T> derive(value: (PlayerState) -> T): StateFlow<T> = derive(value) { it }

    override val mediaMetadata = derive({ it.current }) { it?.toMediaMetadata() }
    override val currentSong: StateFlow<Song?> = stored { song(it) }
    override val currentLyrics: StateFlow<LyricsEntity?> = stored { lyrics(it) }
    override val currentFormat: StateFlow<FormatEntity?> = stored { format(it?.let(::youTubeId)) }

    /** The current track's row in the library. */
    private fun <T> stored(row: MusicDatabase.(String?) -> Flow<T?>): StateFlow<T?> =
        combine(player.database, player.localState.map { it.current?.id }.distinctUntilChanged()) { database, id -> database to id }
            .flatMapLatest { (database, id) ->
                if (database == null) {
                    flowOf(null)
                } else {
                    // Nothing handles an exception of this scope: an unreadable library would end the app.
                    database.row(id).catch { e ->
                        Logger.w("Could not read the library row of $id", e, "IosPlayerController")
                        emit(null)
                    }
                }
            }
            .stateIn(scope, SharingStarted.Lazily, null)

    override val state = derive { it.playbackState }
    override val isPlaying = derive { it.isPlaying }
    override val isEffectivelyPlaying get() = isPlaying
    override val playbackError = derive({ it.error }) { message -> message?.let { PlaybackError(0, it) } }
    override val waitingForNetworkConnection: StateFlow<Boolean> = MutableStateFlow(false)
    override val currentStreamClient: StateFlow<String?> get() = player.streamClient

    override val queueTitle: StateFlow<String?> get() = player.queueTitle
    override val queue = derive({ it.queue }) { it.toQueueItems() }
    override val queueIndex = derive { it.index }
    // Undoing the shuffle is too slow for every position tick, hence the key; the state is read afresh when it changes.
    override val currentMediaItemIndex =
        derive({ Triple(it.queue, it.index, it.shuffle) }) { current.withShuffle(false).index }
    override val userQueueSize: StateFlow<Int> = MutableStateFlow(0)
    override val shuffleModeEnabled = derive { it.shuffle }
    override val repeat = derive { it.repeatMode }
    override val canSkipPrevious = derive { it.current != null }
    override val canSkipNext =
        derive { it.nextIndex(userInitiated = true) != null || (it.autoplay && it.autoplayQueue.isNotEmpty()) }

    override val isMuted: StateFlow<Boolean> get() = player.isMuted
    override val volume: StateFlow<Float> get() = player.volume

    override val events: Flow<PlayerEvent> get() = player.events

    override val currentMediaId: String? get() = mediaMetadata.value?.id
    override val positionMs: Long
        get() = ((player.livePositionSeconds + (player.localState.value.current?.startSeconds ?: 0)) * 1000).toLong()
    override val durationMs: Long? get() = current.durationSeconds.takeIf { it > 0 }?.let { (it * 1000).toLong() }
    override var playWhenReady: Boolean
        // A load paused meanwhile opens paused: it must read as paused, so that a resume reaches the player.
        get() = current.isPlaying || (current.isLoading && player.playsWhenLoaded)
        set(value) = player.local { if (value) player.resume() else player.pause() }
    override val speed: Float get() = player.speed
    override val pitch: Float get() = 1f
    override val itemCount: Int get() = current.queue.size

    override var shouldBlockPlaybackChanges: (() -> Boolean)? = null
    override var allowInternalSync: Boolean = false
    override var onSkipPrevious: (() -> Unit)? = null
    override var onSkipNext: (() -> Unit)? = null
    override var onRestartSong: (() -> Unit)? = null

    private val blocked get() = !allowInternalSync && shouldBlockPlaybackChanges?.invoke() == true

    override fun playQueue(queue: Queue) {
        if (!blocked) player.local { player.playQueue(queue) }
    }

    /** [playQueue] with the shuffle chosen for the new queue; null keeps it only when the setting asks for it. */
    fun playQueue(queue: Queue, shuffle: Boolean?) {
        if (!blocked) player.playQueue(queue, shuffle)
    }

    override fun playNext(items: List<MediaMetadata>) {
        if (!blocked) player.local { player.playNext(items.map { it.toPlayerTrack() }) }
    }

    override fun addToQueue(items: List<MediaMetadata>) {
        if (!blocked) player.local { player.addToQueue(items.map { it.toPlayerTrack() }) }
    }

    override fun startRadioSeamlessly() {
        if (shouldBlockPlaybackChanges?.invoke() != true) player.startRadio()
    }

    override fun togglePlayPause() {
        if (!blocked) player.local { player.togglePlayPause() }
    }

    override fun play() = player.local { player.resume() }

    override fun pause() = player.local { player.pause() }

    override fun stop() = player.local { player.stop() }

    override fun seekTo(position: Long) = player.local { player.seekInVideo(position / 1000.0) }

    override fun seekToNext() {
        player.local { player.next() }
        onSkipNext?.invoke()
    }

    override fun seekToPrevious() = player.local { seekToPreviousHere() }

    private fun seekToPreviousHere() {
        val state = player.localState.value
        if (state.positionSeconds > 3 || state.index <= 0) {
            player.seek(0.0)
            player.resume()
            onRestartSong?.invoke()
        } else {
            player.jumpTo(state.index - 1)
            onSkipPrevious?.invoke()
        }
    }

    override fun setShuffle(enabled: Boolean) {
        if (current.shuffle != enabled) player.local { player.toggleShuffle() }
    }

    override fun setRepeatMode(mode: RepeatMode) = player.local { player.setRepeatMode(mode) }

    override fun setPlaybackSpeed(speed: Float, pitch: Float) = player.setSpeed(speed)

    override fun setVolume(volume: Float) = player.setVolume(volume)

    override fun toggleMute() = player.setMuted(!isMuted.value)

    override fun setMuted(muted: Boolean) = player.setMuted(muted)

    override fun clearUserQueue() = Unit

    override fun skipToQueueItem(index: Int) {
        if (!blocked) player.local { player.joinAll(); player.jumpTo(index) }
    }

    override fun moveQueueItem(from: Int, to: Int, toUserQueue: Boolean) {
        if (!blocked) player.local { player.joinAll(); player.moveQueueItem(from, to) }
    }

    override fun restoreQueueItem(index: Int, item: MediaMetadata) {
        if (!blocked) player.local { player.joinAll(); player.edit { it.withInserted(index, listOf(item.toPlayerTrack())) } }
    }

    override fun itemAt(index: Int): MediaMetadata? = current.withShuffle(false).queue.getOrNull(index)?.toMediaMetadata()

    override fun setQueue(items: List<MediaMetadata>, startIndex: Int, positionMs: Long) = player.local { setQueueHere(items, startIndex, positionMs) }

    private fun setQueueHere(items: List<MediaMetadata>, startIndex: Int, positionMs: Long) {
        if (items.isEmpty()) return player.stop()
        val shuffled = current.shuffle
        // Shuffle only reorders what follows the start track, so the unshuffled start index is also the playback index.
        player.start(
            items.map { it.toPlayerTrack() },
            startIndex,
            autoplayTracks = emptyList(),
            title = queueTitle.value,
            startSeconds = positionMs / 1000.0,
            playNow = playWhenReady,
            shuffle = false,
        )
        if (shuffled) player.edit { it.withShuffle(true) }
    }

    override fun insertItems(index: Int, items: List<MediaMetadata>) {
        val tracks = items.map { it.toPlayerTrack() }
        player.joinAll()
        player.edit { state -> state.editUnshuffled { it.withInserted(index, tracks) } }
    }

    override fun removeItems(fromIndex: Int, toIndex: Int) {
        player.joinAll()
        player.edit { state -> state.editUnshuffled { it.withRemovedRange(fromIndex, toIndex) } }
    }

    override fun clearQueue() = player.local { player.stop() }

    override fun setQueueTitle(title: String?) {
        player.queueTitle.value = title
    }

    /** Tells YouTube Music about a like or unlike; the application sets it, and it decides whether there is an account to tell. */
    var onLikeChanged: ((SongEntity) -> Unit)? = null

    /** The same for an episode saved for later or taken out again; the second argument is its entry in the account's list, when it leaves it. */
    var onEpisodeSaved: ((SongEntity, String?) -> Unit)? = null

    override fun toggleLike() {
        val track = player.localState.value.current ?: return
        toggleLike(track.toMediaMetadata())
    }

    override fun toggleLibrary() {
        player.localState.value.current?.let { toggleLibrary(it.toMediaMetadata()) }
    }

    /** Likes or unlikes [song] in the library, as MusicService.toggleLike does; a song the library does not have is stored first. */
    fun toggleLike(song: MediaMetadata) =
        editSong(song) { entity ->
            // As MusicService.toggleEpisodeSaveForLater: an episode is saved for later instead of liked.
            if (entity.isEpisode) {
                val saved = entity.copy(inLibrary = if (entity.inLibrary == null) nowLocalDateTime() else null)
                update(saved)
                onEpisodeSaved?.invoke(saved, if (saved.inLibrary == null) getSetVideoId(entity.id)?.setVideoId else null)
                return@editSong
            }
            val toggled = entity.toggleLike(syncToYouTube = false)
            update(toggled)
            onLikeChanged?.invoke(toggled)
        }

    /** Adds [song] to the library or takes it out, as MusicService.toggleLibrary does. */
    fun toggleLibrary(song: MediaMetadata) =
        editSong(song) { entity ->
            (if (entity.inLibrary != null) entity.libraryRemoveToken else entity.libraryAddToken)
                ?.let { YouTube.feedback(listOf(it)) }
            update(entity.toggleLibrary())
        }

    private fun editSong(song: MediaMetadata, edit: suspend MusicDatabase.(SongEntity) -> Unit) {
        val database = player.database.value ?: return
        scope.launch {
            // Nothing handles an exception of this scope.
            try {
                database.insert(song)
                database.songEntity(song.id)?.let { database.edit(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.w("Could not change ${song.id} in the library", e, "IosPlayerController")
            }
        }
    }

    init {
        // The lock screen and Control Centre's like, in step with the app's star.
        val like = MPRemoteCommandCenter.sharedCommandCenter().likeCommand
        like.localizedTitle = localizedString("like")
        like.localizedShortTitle = localizedString("like")
        like.addTargetWithHandler { _ ->
            if (current.current == null) return@addTargetWithHandler MPRemoteCommandHandlerStatusNoSuchContent
            toggleLike()
            MPRemoteCommandHandlerStatusSuccess
        }
        scope.launch {
            currentSong.map { song ->
                // An episode is saved for later instead, as toggleLike does.
                song?.song?.let { if (it.isEpisode) it.inLibrary != null else it.liked } == true
            }.distinctUntilChanged().collect { like.active = it }
        }
    }

    override fun refreshSongMetadata(song: Song) = player.refreshMetadata(song.toMediaMetadata())

    override fun dispose() = Unit
}
