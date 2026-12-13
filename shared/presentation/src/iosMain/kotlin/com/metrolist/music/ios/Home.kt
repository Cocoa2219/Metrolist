package com.metrolist.music.ios

import co.touchlab.kermit.Logger
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.EpisodeItem
import com.metrolist.innertube.models.PodcastItem
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.pages.HomePage
import com.metrolist.music.constants.ContentCountryKey
import com.metrolist.music.constants.ContentLanguageKey
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.localizedString
import com.metrolist.music.db.entities.Artist
import com.metrolist.music.playback.SampleMode
import com.metrolist.music.utils.dataStore
import com.metrolist.music.viewmodels.HomeStateHolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

data class HomeState(
    val shelves: List<Shelf> = emptyList(),
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    /** Set when nothing could be loaded; there are no shelves then. */
    val error: String? = null,
    /** The titles of the feed's filters; none with SampleMode on. */
    val chips: List<String> = emptyList(),
    val selectedChip: String? = null,
    /** The filter whose feed is on its way; the shelves on screen are still the previous ones. */
    val loadingChip: String? = null,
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

    /**
     * The keys of the feed's shelves in the order they were shown, and which filter and order they
     * were shown for: shelves that arrive later go below them, so nothing on screen is pushed down.
     */
    private var shownKeys: List<String> = emptyList()
    private var shownFor: Pair<String?, Long?>? = null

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
            shownFor = null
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

    /** Switches the feed to the filter titled [title], or back to the whole home when that one is selected. */
    fun toggleChip(title: String) {
        val holder = holder ?: return
        holder.homePage.value?.chips?.firstOrNull { it.title == title }?.let { holder.toggleChip(it) }
    }

    private suspend fun loadSample() {
        // A short pause so that the loading state can be seen.
        delay(200)
        _state.value = HomeState(SampleData.home().mapNotNull { it.distinctOrNull() }.uniqueKeys(), isLoading = false)
    }

    private fun observe(holder: HomeStateHolder) {
        scope.launch {
            combine(
                holder.shelves(randomOrder()), holder.homePage, holder.isRefreshing, holder.selectedChip,
            ) { feed, home, isRefreshing, selectedChip ->
                val isLoaded = feed.loaded
                val shelves = feed.pinned + inShownOrder(feed, remember = isLoaded && !isRefreshing)
                // The feed stays hidden until the first phase is over, so that the local shelves are not pushed down by the feed's.
                val isLoading = !isLoaded && (!isRefreshing || shelves.isEmpty())
                feed.chip to HomeState(
                    shelves = shelves,
                    isLoading = isLoading,
                    isRefreshing = isRefreshing,
                    // The holder keeps a failed feed request to itself; no feed and nothing local is that failure.
                    error =
                        if (isLoaded && shelves.isEmpty() && home == null) {
                            val online = SharedDependencies.networkConnectivity.isCurrentlyConnected()
                            localizedString(if (online) "error_unknown" else "error_no_internet")
                        } else {
                            null
                        },
                    chips = home?.chips.orEmpty().map { it.title },
                    selectedChip = selectedChip?.title,
                )
            }.combine(holder.loadingChip) { (shelvesChip, state), loading ->
                // The holder clears its flag as soon as the feed is in; the shelves are rebuilt a moment later.
                state.copy(loadingChip = loading?.title ?: state.selectedChip?.takeIf { it != shelvesChip })
            }.collect { _state.value = it }
        }
        holder.loadHomeData()
        reloadOnLocaleChange()
    }

    /**
     * [feed]'s shelves with those already shown first, in the order they were shown in. While [remember]
     * is off (loading, or a pull to refresh is under way) the order is followed but not extended.
     */
    private fun inShownOrder(feed: Feed, remember: Boolean): List<Shelf> {
        val feedId = feed.chip to feed.seed
        if (shownFor != feedId) {
            shownFor = feedId
            shownKeys = emptyList()
        }
        val byKey = feed.shelves.associateBy { it.key }
        val shown = shownKeys.mapNotNull { byKey[it] }
        val shownSet = shown.mapTo(HashSet()) { it.key }
        val ordered = shown + feed.shelves.filterNot { it.key in shownSet }
        if (remember) shownKeys = ordered.map { it.key }
        return ordered
    }

    /** A new content language or country reloads the feed, which Android leaves as it is until a pull to refresh. */
    private fun reloadOnLocaleChange() {
        scope.launch {
            PlatformContext.INSTANCE.dataStore.data
                .map { it[ContentLanguageKey] to it[ContentCountryKey] }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    // observeSettings sets YouTube.locale from the same change in a collector of its own, so
                    // the reload waits for it; a change that leaves the locale as it was waits the full second.
                    val before = YouTube.locale
                    withTimeoutOrNull(1_000) { while (YouTube.locale == before) delay(20) }
                    refresh()
                }
        }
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

/**
 * [pinned] go above [shelves], which are in the [seed]'s random order when there is one; built for the filter titled [chip].
 * [loaded] once the holder's first phase is over, with the local shelves it built in.
 */
private class Feed(val pinned: List<Shelf>, val shelves: List<Shelf>, val chip: String?, val seed: Long?, val loaded: Boolean)

/** The selected filter and what Android's home fetches for the podcasts one. */
private class ChipFeed(val selected: HomePage.Chip?, val shows: List<PodcastItem>, val episodesForLater: List<SongItem>) {
    val isPodcasts get() = selected?.title?.contains("Podcast", ignoreCase = true) == true
}

/** Sections of the podcasts feed that Android leaves out because its own shelves stand for them. */
private val PODCAST_SECTIONS_SHOWN_APART = listOf("your shows", "episodes for later", "podcast channels", "new episodes")

/**
 * In the order of Android's home screen; a section with nothing in it is left out. With a filter
 * selected only the feed's sections are shown, under the user's shows and saved episodes for the podcasts one.
 * As a [Feed], with the filter they were built for.
 */
private fun HomeStateHolder.shelves(randomOrder: Flow<Long?>): Flow<Feed> =
    combine(
        combine(quickPicks, keepListening, accountPlaylists, forgottenFavorites, isLoading) { quickPicks, keepListening, playlists, forgotten, loading ->
            // The holder is idle until its first load starts and sets these two during its first phase.
            (!loading && keepListening != null && forgotten != null) to listOf(
                Shelf(localizedString("quick_picks"), quickPicks.orEmpty().map { it.toItem() }, ShelfStyle.SONGS) to Tier.TOP,
                Shelf(localizedString("keep_listening"), keepListening.orEmpty().map { it.toItem() }) to Tier.MIDDLE,
                Shelf(localizedString("your_youtube_playlists"), playlists.orEmpty().toItems()) to Tier.MIDDLE,
                Shelf(localizedString("forgotten_favorites"), forgotten.orEmpty().map { it.toItem() }, ShelfStyle.SONGS) to Tier.MIDDLE,
            )
        },
        similarRecommendations,
        combine(homePage, explorePage) { home, explore -> home to explore },
        combine(selectedChip, savedPodcastShows, episodesForLater) { chip, shows, later -> ChipFeed(chip, shows, later) },
        randomOrder,
    ) { (loaded, local), similar, (home, explore), chip, seed ->
        val similarTo = localizedString("similar_to")
        val sections =
            home?.sections.orEmpty().filterNot { section ->
                chip.isPodcasts && PODCAST_SECTIONS_SHOWN_APART.any { it in section.title.lowercase() }
            }
        val shelves =
            buildList {
                if (chip.selected == null) {
                    addAll(local)
                    similar?.forEach {
                        val items = it.items.toItems()
                        add(Shelf(it.title.title, items, items.shelfStyle(), label = similarTo, thumbnail = it.title.thumbnailUrl, isThumbnailRound = it.title is Artist) to Tier.BOTTOM)
                    }
                }
                sections.forEach {
                    val items = it.items.toItems()
                    val shelf = Shelf(it.title, items, items.shelfStyle(), label = it.label, thumbnail = it.thumbnail, isThumbnailRound = it.endpoint?.isArtistEndpoint == true)
                    add(shelf to Tier.BOTTOM)
                }
                if (chip.selected == null) {
                    explore?.let { add(Shelf(localizedString("new_release_albums"), it.newReleaseAlbums.toItems()) to Tier.BOTTOM) }
                }
            }.mapNotNull { (shelf, tier) -> shelf.distinctOrNull()?.let { it to tier } }
        val pinned = if (chip.isPodcasts) podcastShelves(chip, home).mapNotNull { it.distinctOrNull() } else emptyList()
        val keyed = (pinned + shelves.map { it.first }).uniqueKeys()
        val tiered = keyed.drop(pinned.size).zip(shelves) { shelf, (_, tier) -> shelf to tier }
        val ordered =
            if (seed == null) {
                tiered
            } else {
                // Seeded per shelf, so that one keeps its place while others come and go.
                tiered.sortedByDescending { (shelf, tier) ->
                    tier.base + Random(seed + shelf.title.hashCode()).nextInt(tier.from, tier.until)
                }
            }
        Feed(keyed.take(pinned.size), ordered.map { it.first }, chip.selected?.title, seed, loaded)
    }

/** Numbers the second and later shelves with the same key, so that each can be told apart. */
private fun List<Shelf>.uniqueKeys(): List<Shelf> {
    val used = HashSet<String>()
    return map { shelf ->
        var key = shelf.key
        var count = 1
        while (!used.add(key)) key = "${shelf.key}#${++count}"
        if (key == shelf.key) shelf else shelf.copy(key = key)
    }
}

private fun Shelf.distinctOrNull(): Shelf? = items.distinctBy { it.id }.takeIf { it.isNotEmpty() }?.let { copy(items = it) }

/** What Android pins above the podcasts feed: the user's shows and saved episodes, or with no shows the podcasts of the feed's episodes. */
private fun podcastShelves(chip: ChipFeed, home: HomePage?): List<Shelf> {
    val featured =
        if (chip.shows.isNotEmpty()) {
            emptyList()
        } else {
            // ponytail: the first ten in feed order; Android draws ten at random.
            home?.sections.orEmpty().flatMap { it.items }.filterIsInstance<EpisodeItem>().mapNotNull { episode ->
                episode.podcast?.let { Item(it.id, ItemKind.PLAYLIST, it.name, episode.author?.name, episode.thumbnail, false) }
            }.distinctBy { it.id }.take(10)
        }
    return listOf(
        shelf(localizedString("your_shows"), chip.shows.toItems()),
        shelf(localizedString("episodes_for_later"), chip.episodesForLater.toItems()),
        shelf(localizedString("podcast_channels"), featured),
    )
}

private fun shelf(title: String, items: List<Item>) = Shelf(title, items, items.shelfStyle())
