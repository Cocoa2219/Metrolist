/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.di

import androidx.media3.database.DatabaseProvider
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.metrolist.music.constants.MaxSongCacheSizeKey
import com.metrolist.music.db.DatabaseDao
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.newInternalDatabaseInstance
import com.metrolist.music.ui.screens.wrapped.WrappedAudioService
import com.metrolist.music.ui.screens.wrapped.WrappedManager
import com.metrolist.music.utils.NetworkConnectivityObserver
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.getArtistSeparator
import com.metrolist.music.utils.get
import com.metrolist.music.R
import com.metrolist.music.connect.ConnectManager
import com.metrolist.music.connect.ConnectPlayback
import com.metrolist.music.connect.NsdLanDiscovery
import com.metrolist.music.connect.SocketLanTransport
import com.metrolist.music.eq.EqualizerService
import com.metrolist.music.eq.data.EQProfileRepository
import com.metrolist.music.listentogether.AndroidListenTogetherPlatform
import com.metrolist.music.listentogether.ListenTogetherClient
import com.metrolist.music.listentogether.ListenTogetherManager
import com.metrolist.music.lyrics.LyricsHelper
import com.metrolist.music.playback.DownloadUtil
import com.metrolist.music.playback.MediaLibrarySessionCallback
import com.metrolist.music.ui.screens.equalizer.EQViewModel
import com.metrolist.music.ui.screens.equalizer.wizard.WizardViewModel
import com.metrolist.music.utils.SyncUtils
import com.metrolist.music.viewmodels.AccountSettingsViewModel
import com.metrolist.music.viewmodels.AccountViewModel
import com.metrolist.music.viewmodels.AlbumViewModel
import com.metrolist.music.viewmodels.ArtistAlbumsViewModel
import com.metrolist.music.viewmodels.ArtistItemsViewModel
import com.metrolist.music.viewmodels.ArtistSongsViewModel
import com.metrolist.music.viewmodels.ArtistViewModel
import com.metrolist.music.viewmodels.AutoPlaylistViewModel
import com.metrolist.music.viewmodels.BackupRestoreViewModel
import com.metrolist.music.viewmodels.BrowseViewModel
import com.metrolist.music.viewmodels.CachePlaylistViewModel
import com.metrolist.music.viewmodels.ChartsViewModel
import com.metrolist.music.viewmodels.HistoryViewModel
import com.metrolist.music.viewmodels.HomeViewModel
import com.metrolist.music.viewmodels.LibraryAlbumsViewModel
import com.metrolist.music.viewmodels.LibraryArtistsViewModel
import com.metrolist.music.viewmodels.LibraryMixViewModel
import com.metrolist.music.viewmodels.LibraryPlaylistsViewModel
import com.metrolist.music.viewmodels.LibraryPodcastsViewModel
import com.metrolist.music.viewmodels.LibrarySongsViewModel
import com.metrolist.music.viewmodels.LocalPlaylistViewModel
import com.metrolist.music.viewmodels.LocalSearchViewModel
import com.metrolist.music.viewmodels.LyricsMenuViewModel
import com.metrolist.music.viewmodels.LyricsViewModel
import com.metrolist.music.viewmodels.MoodAndGenresViewModel
import com.metrolist.music.viewmodels.NewReleaseViewModel
import com.metrolist.music.viewmodels.OnlinePlaylistViewModel
import com.metrolist.music.viewmodels.OnlinePodcastViewModel
import com.metrolist.music.viewmodels.OnlineSearchSuggestionViewModel
import com.metrolist.music.viewmodels.OnlineSearchViewModel
import com.metrolist.music.viewmodels.PlaylistsViewModel
import com.metrolist.music.viewmodels.StatsViewModel
import com.metrolist.music.viewmodels.TopPlaylistViewModel
import com.metrolist.music.viewmodels.YouTubeBrowseViewModel
import com.metrolist.music.widget.MetrolistWidgetManager
import com.metrolist.music.widget.PlaylistWidgetManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.factoryOf
import org.koin.core.module.dsl.singleOf
import org.koin.core.module.dsl.viewModel
import org.koin.core.module.dsl.viewModelOf
import org.koin.dsl.module

val appModule =
    module {
        single(ApplicationScopeQualifier) { CoroutineScope(SupervisorJob() + Dispatchers.Default) }
        single { InternalDatabase.newInternalDatabaseInstance(androidContext()) }
        single<DatabaseDao> { get<InternalDatabase>().dao }
        single { MusicDatabase(get<InternalDatabase>()) }
        single<DatabaseProvider> { StandaloneDatabaseProvider(androidContext()) }
        single<Cache>(PlayerCacheQualifier) {
            val cacheSize = androidContext().dataStore[MaxSongCacheSizeKey] ?: 1024
            val evictor =
                when (cacheSize) {
                    -1 -> NoOpCacheEvictor()
                    else -> LeastRecentlyUsedCacheEvictor(cacheSize * 1024 * 1024L)
                }
            SimpleCache(androidContext().filesDir.resolve("exoplayer"), evictor, get())
        }
        single<Cache>(DownloadCacheQualifier) {
            SimpleCache(androidContext().filesDir.resolve("download"), NoOpCacheEvictor(), get())
        }
        single { NetworkConnectivityObserver(androidContext()) }
        single { WrappedManager(get(), androidContext()) }
        single { WrappedAudioService(androidContext()) }

        single {
            val context = androidContext()
            ConnectManager(context, NsdLanDiscovery(context), SocketLanTransport()) {
                context.getString(R.string.connect_unknown_device, it)
            }
        }
        singleOf(::ConnectPlayback)
        single { DownloadUtil(androidContext(), get(), get(), get(DownloadCacheQualifier), get(PlayerCacheQualifier)) }
        singleOf(::EQProfileRepository)
        singleOf(::EqualizerService)
        single {
            val context = androidContext()
            val platform = AndroidListenTogetherPlatform(context)
            ListenTogetherClient(context, get(), platform, platform, platform, userAgent = context.packageName)
        }
        single {
            val context = androidContext()
            ListenTogetherManager(get(), context) { getArtistSeparator(context) }
        }
        singleOf(::MetrolistWidgetManager)
        single { PlaylistWidgetManager(androidContext(), get(), get(ApplicationScopeQualifier)) }
        singleOf(::SyncUtils)

        factoryOf(::LyricsHelper)
        factoryOf(::MediaLibrarySessionCallback)

        viewModelOf(::AccountSettingsViewModel)
        viewModelOf(::AccountViewModel)
        viewModelOf(::AlbumViewModel)
        viewModelOf(::ArtistAlbumsViewModel)
        viewModelOf(::ArtistItemsViewModel)
        viewModelOf(::ArtistSongsViewModel)
        viewModelOf(::ArtistViewModel)
        viewModelOf(::AutoPlaylistViewModel)
        viewModelOf(::BackupRestoreViewModel)
        viewModelOf(::BrowseViewModel)
        viewModel { CachePlaylistViewModel(androidContext(), get(), get(PlayerCacheQualifier)) }
        viewModelOf(::ChartsViewModel)
        viewModelOf(::EQViewModel)
        viewModelOf(::HistoryViewModel)
        viewModelOf(::HomeViewModel)
        viewModelOf(::LibraryAlbumsViewModel)
        viewModelOf(::LibraryArtistsViewModel)
        viewModelOf(::LibraryMixViewModel)
        viewModelOf(::LibraryPlaylistsViewModel)
        viewModelOf(::LibraryPodcastsViewModel)
        viewModelOf(::LibrarySongsViewModel)
        viewModelOf(::LocalPlaylistViewModel)
        viewModelOf(::LocalSearchViewModel)
        viewModelOf(::LyricsMenuViewModel)
        viewModelOf(::LyricsViewModel)
        viewModelOf(::MoodAndGenresViewModel)
        viewModelOf(::NewReleaseViewModel)
        viewModelOf(::OnlinePlaylistViewModel)
        viewModelOf(::OnlinePodcastViewModel)
        viewModelOf(::OnlineSearchSuggestionViewModel)
        viewModelOf(::OnlineSearchViewModel)
        viewModelOf(::PlaylistsViewModel)
        viewModelOf(::StatsViewModel)
        viewModelOf(::TopPlaylistViewModel)
        viewModelOf(::WizardViewModel)
        viewModelOf(::YouTubeBrowseViewModel)
    }
