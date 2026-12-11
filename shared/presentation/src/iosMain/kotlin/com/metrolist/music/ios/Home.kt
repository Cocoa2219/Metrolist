package com.metrolist.music.ios

import co.touchlab.kermit.Logger
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.localizedString
import com.metrolist.music.playback.SampleMode
import com.metrolist.music.viewmodels.HomeStateHolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.random.Random

data class HomeState(
    val shelves: List<Shelf> = emptyList(),
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    /** Set when nothing could be loaded; there are no shelves then. */
    val error: String? = null,
)

/** The Home tab: the sections of Android's home screen as shelves, or the sample home with SampleMode on. */
class HomeModel : ScreenModel() {
    private val holder: HomeStateHolder? =
        if (SampleMode.isEnabled) {
            null
        } else {
            runCatching {
                HomeStateHolder(
                    scope,
                    PlatformContext.INSTANCE,
                    SharedDependencies.database,
                    SharedDependencies.syncUtils,
                    SharedDependencies.networkConnectivity,
                )
            }.onFailure { Logger.e(it, "HomeModel") { "The home could not be created" } }.getOrNull()
        }

    private val _state = MutableStateFlow(HomeState())

    /** What the random order of the shelves is drawn from: the same until the next refresh, as on Android. */
    private val orderSeed = MutableStateFlow(Random.nextLong())
    val state: StateFlow<HomeState> = _state.asStateFlow()

    init {
        when {
            holder != null -> observe(holder)
            SampleMode.isEnabled -> scope.launch { loadSample() }
            else -> _state.value = HomeState(isLoading = false, error = localizedString("error_unknown"))
        }
    }

    /** Returns when the reload is over, for pull to refresh. */
    @Throws(CancellationException::class)
    suspend fun refresh() {
        if (holder != null) {
            orderSeed.value = Random.nextLong()
            holder.refresh()
            holder.isRefreshing.first { !it }
        } else if (SampleMode.isEnabled) {
            _state.update { it.copy(isRefreshing = true) }
            loadSample()
        }
    }

    /** Asks for the next page of the feed; nothing happens when there is none or one is on its way. */
    fun loadMore() {
        holder?.run { loadMoreYouTubeItems(homePage.value?.continuation) }
    }

    private suspend fun loadSample() {
        // A short pause so that the loading state can be seen.
        delay(200)
        _state.value = HomeState(SampleData.home().filter { it.items.isNotEmpty() }, isLoading = false)
    }

    private fun observe(holder: HomeStateHolder) {
        // The holder is idle until its first load starts, so "loaded" is a load seen through to its end.
        val loaded = holder.isLoading.dropWhile { !it }.map { !it }.onStart { emit(false) }
        scope.launch {
            combine(holder.shelves(randomOrder()), holder.homePage, loaded, holder.isRefreshing) { shelves, home, isLoaded, isRefreshing ->
                HomeState(
                    shelves = shelves,
                    isLoading = !isLoaded && shelves.isEmpty(),
                    isRefreshing = isRefreshing,
                    // The holder keeps a failed feed request to itself; no feed and nothing local is that failure.
                    error =
                        if (isLoaded && shelves.isEmpty() && home == null) {
                            val online = SharedDependencies.networkConnectivity.isCurrentlyConnected()
                            localizedString(if (online) "error_unknown" else "error_no_internet")
                        } else {
                            null
                        },
                )
            }.collect { _state.value = it }
        }
        holder.loadHomeData()
    }

    /** The seed while the home is to be shuffled, else null. */
    private fun randomOrder(): Flow<Long?> =
        combine(settingsSnapshots().map { it.isOn(BoolSetting.RANDOMIZE_HOME_ORDER) }.distinctUntilChanged(), orderSeed) { randomize, seed ->
            seed.takeIf { randomize }
        }
}

/** Android's weights for the random home order: a base per kind of section and the range of its random part. */
private enum class Tier(val base: Int, val from: Int, val until: Int) {
    TOP(500, -200, 400),
    MIDDLE(300, -100, 400),
    BOTTOM(100, -50, 50),
}

/** In the order of Android's home screen; a section with nothing in it is left out. */
private fun HomeStateHolder.shelves(randomOrder: Flow<Long?>): Flow<List<Shelf>> =
    combine(
        combine(quickPicks, keepListening, accountPlaylists, forgottenFavorites) { quickPicks, keepListening, playlists, forgotten ->
            listOf(
                Shelf(localizedString("quick_picks"), quickPicks.orEmpty().map { it.toItem() }, ShelfStyle.SONGS) to Tier.TOP,
                Shelf(localizedString("keep_listening"), keepListening.orEmpty().map { it.toItem() }) to Tier.MIDDLE,
                Shelf(localizedString("your_youtube_playlists"), playlists.orEmpty().toItems()) to Tier.MIDDLE,
                Shelf(localizedString("forgotten_favorites"), forgotten.orEmpty().map { it.toItem() }, ShelfStyle.SONGS) to Tier.MIDDLE,
            )
        },
        similarRecommendations,
        homePage,
        explorePage,
        randomOrder,
    ) { local, similar, home, explore, seed ->
        val similarTo = localizedString("similar_to")
        val shelves =
            buildList {
                addAll(local)
                similar?.forEach { add(shelf("$similarTo ${it.title.title}", it.items.toItems()) to Tier.BOTTOM) }
                home?.sections?.forEach { add(shelf(it.title, it.items.toItems()) to Tier.BOTTOM) }
                explore?.let { add(Shelf(localizedString("new_release_albums"), it.newReleaseAlbums.toItems()) to Tier.BOTTOM) }
            }.mapNotNull { (shelf, tier) ->
                val items = shelf.items.distinctBy { it.id }
                if (items.isEmpty()) null else shelf.copy(items = items) to tier
            }
        val ordered =
            if (seed == null) {
                shelves
            } else {
                // Seeded per shelf, so that one keeps its place while others come and go.
                shelves.sortedByDescending { (shelf, tier) ->
                    tier.base + Random(seed + shelf.title.hashCode()).nextInt(tier.from, tier.until)
                }
            }
        ordered.map { it.first }
    }

private fun shelf(title: String, items: List<Item>) = Shelf(title, items, items.shelfStyle())
