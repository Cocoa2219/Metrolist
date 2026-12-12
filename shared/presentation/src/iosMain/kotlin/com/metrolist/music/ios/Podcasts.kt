package com.metrolist.music.ios

import co.touchlab.kermit.Logger
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.localizedString
import com.metrolist.music.playback.SampleMode
import com.metrolist.music.viewmodels.LibraryPodcastsStateHolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * The Podcasts page, as the first tab of Android's library podcasts: the "New episodes" and
 * "Episodes for later" playlists, then the shows the user subscribed to. Nothing with SampleMode on.
 */
class PodcastsModel : ScreenModel() {
    private val holder: LibraryPodcastsStateHolder? =
        if (SampleMode.isEnabled) {
            null
        } else {
            runCatching {
                LibraryPodcastsStateHolder(scope, PlatformContext.INSTANCE, SharedDependencies.database, SharedDependencies.syncUtils)
            }.onFailure { Logger.e(it, "PodcastsModel") { "The podcasts could not be created" } }.getOrNull()
        }

    private val _items = MutableStateFlow<List<Item>>(emptyList())

    /** Every row opens as a playlist. */
    val items: StateFlow<List<Item>> = _items.asStateFlow()

    init {
        if (holder != null) {
            scope.launch {
                combine(holder.rdpnPlaylist, holder.sePlaylist, holder.savedEpisodes, holder.subscribedChannels) { newEpisodes, later, saved, shows ->
                    listOf(
                        Item("RDPN", ItemKind.PLAYLIST, localizedString("new_episodes"), newEpisodes?.songCountText, newEpisodes?.thumbnail, false),
                        Item(
                            "SE", ItemKind.PLAYLIST, localizedString("episodes_for_later"), later?.songCountText,
                            later?.thumbnail ?: saved.firstOrNull()?.song?.thumbnailUrl, false,
                        ),
                    ) + shows.map { Item(it.id, ItemKind.PLAYLIST, it.title, it.author, it.thumbnailUrl, false) }
                }.collect { _items.value = it }
            }
        }
    }

    /** Fetches the two playlists and the account's subscriptions again; returns when that is over, for pull to refresh. */
    @Throws(CancellationException::class)
    suspend fun refresh() {
        try {
            holder?.refreshAll()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Logger.e(e, "PodcastsModel") { "The podcasts could not be refreshed" }
        }
    }
}
