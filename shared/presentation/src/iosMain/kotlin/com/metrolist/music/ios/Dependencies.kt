package com.metrolist.music.ios

import co.touchlab.kermit.Logger
import com.metrolist.music.connect.ConnectManager
import com.metrolist.music.connect.ConnectPlayback
import com.metrolist.music.connect.NetworkLan
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.localizedString
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.createMusicDatabase
import com.metrolist.music.eq.EqualizerService
import com.metrolist.music.eq.data.EQProfileRepository
import com.metrolist.music.listentogether.IosListenTogetherPlatform
import com.metrolist.music.listentogether.ListenTogetherClient
import com.metrolist.music.listentogether.ListenTogetherManager
import com.metrolist.music.lyrics.LyricsHelper
import com.metrolist.music.lyrics.LyricsPhonetics
import com.metrolist.music.playback.DownloadRepository
import com.metrolist.music.playback.IosDownloadRepository
import com.metrolist.music.playback.IosPlayer
import com.metrolist.music.playback.IosPlayerController
import com.metrolist.music.playback.PlayerController
import com.metrolist.music.recognition.AudioRecorder
import com.metrolist.music.recognition.IosAudioRecorder
import com.metrolist.music.utils.NetworkConnectivityObserver
import com.metrolist.music.utils.SyncUtils
import com.mocharealm.accompanist.lyrics.phonetics.data.CantoneseData
import com.mocharealm.accompanist.lyrics.phonetics.data.JapaneseData
import com.mocharealm.accompanist.lyrics.phonetics.data.MandarinData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.koin.core.context.startKoin
import org.koin.dsl.module
import platform.Foundation.NSBundle

// The iOS counterpart of the Android appModule.
private val iosModule =
    module {
        single { PlatformContext.INSTANCE }
        single { createMusicDatabase() }
        single { NetworkConnectivityObserver(get()) }
        single { EQProfileRepository(get()) }
        single { EqualizerService() }
        single { CoroutineScope(SupervisorJob() + Dispatchers.Default) }
        single { SyncUtils(get(), get(), get()) }
        factory { LyricsHelper(get(), get()) }
        single<PlayerController> { IosPlayerController }
        single { IosDownloadRepository(get(), get()) }
        single<DownloadRepository> { get<IosDownloadRepository>() }
        single<AudioRecorder> { IosAudioRecorder() }
        single {
            val lan = NetworkLan()
            ConnectManager(get(), lan, lan) { localizedString("connect_unknown_device", it) }
        }
        single { ConnectPlayback(get(), get()) }
        single {
            val platform = IosListenTogetherPlatform()
            ListenTogetherClient(get(), get(), platform, platform, platform, userAgent = NSBundle.mainBundle.bundleIdentifier.orEmpty())
        }
        single { ListenTogetherManager(get(), get()) { " ${localizedString("and")} " } }
    }

/** What Swift takes out of the container. */
object SharedDependencies : KoinComponent {
    val database: MusicDatabase by inject()
    val syncUtils: SyncUtils by inject()
    internal val lyricsHelper: LyricsHelper by inject()
    internal val downloads: IosDownloadRepository by inject()
    val networkConnectivity: NetworkConnectivityObserver by inject()
    val connectManager: ConnectManager by inject()
    val connectPlayback: ConnectPlayback by inject()
    val listenTogetherManager: ListenTogetherManager by inject()
    val audioRecorder: AudioRecorder by inject()
    internal val equalizerProfiles: EQProfileRepository by inject()
    internal val equalizerService: EqualizerService by inject()
}

/**
 * Starts the container and hands the player to Connect and Listen Together. Call once on the main
 * thread at launch, after the Connect crypto bridge is installed.
 */
fun doInitKoin() {
    val koin = startKoin { modules(iosModule) }.koin
    // The packs are copied into the app bundle by syncPhoneticPacks and read on first use.
    LyricsPhonetics.initialize(PlatformContext.INSTANCE) { packs ->
        listOf(MandarinData.mainland(packs), MandarinData.taiwan(packs), CantoneseData.hongKong(packs), JapaneseData.japanese(packs))
    }
    runCatching { startEqualizer() }
        .onFailure { Logger.e(it, "Dependencies") { "The equalizer could not be started" } }
    runCatching { IosPlayer.attach(koin.get(), koin.get()) }
        .onFailure { Logger.e(it, "Dependencies") { "The library could not be opened" } }
    runCatching { startTracklists() }
        .onFailure { Logger.e(it, "Dependencies") { "The tracklists could not be started" } }
    IosPlayerController.onLikeChanged = {
        SharedDependencies.syncUtils.likeSong(it)
        autoDownloadLiked(it)
    }
    // Neither feature has run on a device yet; a failure here must not take the launch down with it.
    runCatching {
        SharedDependencies.connectPlayback.attach(IosPlayerController)
        IosPlayer.attachConnect(SharedDependencies.connectPlayback)
        SharedDependencies.listenTogetherManager.run {
            initialize()
            setPlayerConnection(IosPlayerController)
        }
    }.onFailure { Logger.e(it, "Dependencies") { "Connect or Listen Together failed to start" } }
    IosPlayerController.onEpisodeSaved = { episode, setVideoId ->
        SharedDependencies.syncUtils.saveEpisode(episode.id, episode.inLibrary != null, setVideoId)
    }
}
