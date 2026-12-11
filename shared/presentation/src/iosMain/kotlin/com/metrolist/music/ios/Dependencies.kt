package com.metrolist.music.ios

import co.touchlab.kermit.Logger
import com.metrolist.music.connect.ConnectManager
import com.metrolist.music.connect.ConnectPlayback
import com.metrolist.music.connect.NetworkLan
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.localizedString
import com.metrolist.music.db.createMusicDatabase
import com.metrolist.music.listentogether.IosListenTogetherPlatform
import com.metrolist.music.listentogether.ListenTogetherClient
import com.metrolist.music.listentogether.ListenTogetherManager
import com.metrolist.music.playback.IosPlayerController
import com.metrolist.music.playback.PlayerController
import com.metrolist.music.recognition.AudioRecorder
import com.metrolist.music.recognition.IosAudioRecorder
import com.metrolist.music.utils.NetworkConnectivityObserver
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.koin.core.context.startKoin
import org.koin.dsl.module
import platform.Foundation.NSBundle

// The iOS counterpart of the Android appModule. Everything is created on first use, so the
// database stays closed until something asks for it.
private val iosModule =
    module {
        single { PlatformContext.INSTANCE }
        single { createMusicDatabase() }
        single { NetworkConnectivityObserver(get()) }
        single<PlayerController> { IosPlayerController }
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
    val connectPlayback: ConnectPlayback by inject()
    val listenTogetherManager: ListenTogetherManager by inject()
    val audioRecorder: AudioRecorder by inject()
}

/**
 * Starts the container and hands the player to Connect and Listen Together. Call once on the main
 * thread at launch, after the Connect crypto bridge is installed.
 */
fun doInitKoin() {
    startKoin { modules(iosModule) }
    // Neither feature has run on a device yet; a failure here must not take the launch down with it.
    runCatching {
        SharedDependencies.connectPlayback.attach(IosPlayerController)
        SharedDependencies.listenTogetherManager.run {
            initialize()
            setPlayerConnection(IosPlayerController)
        }
    }.onFailure { Logger.e(it, "Dependencies") { "Connect or Listen Together failed to start" } }
}
