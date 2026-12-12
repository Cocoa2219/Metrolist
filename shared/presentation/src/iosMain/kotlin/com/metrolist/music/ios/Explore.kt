package com.metrolist.music.ios

import com.metrolist.music.core.PlatformContext
import com.metrolist.music.playback.SampleMode
import com.metrolist.music.viewmodels.ChartsStateHolder
import com.metrolist.music.viewmodels.MoodAndGenresStateHolder
import com.metrolist.music.viewmodels.YouTubeBrowseStateHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

// The explore destinations: moods and genres, charts, new releases.

/**
 * A shared state holder loaded to completion: Swift keeps calling plain suspend functions and gets
 * the flat models, the holder's own launches run inside the call and are cancelled with it. Only for
 * holders whose launches end (no stateIn on the scope).
 */
private suspend fun <H> loaded(create: (CoroutineScope) -> H): H = coroutineScope { create(this) }

/** These holders report a failure only by staying empty. */
private fun <T> T?.orLoadFailure(): T = this ?: throw IllegalStateException(loadFailureText())

/** The id carries the params because the moods share one browse id. */
@Throws(Throwable::class)
suspend fun browseCategories(): List<BrowseCategory> =
    if (sampleMode) {
        sample { categories() }
    } else {
        loaded(::MoodAndGenresStateHolder).moodAndGenres.value.orLoadFailure().flatMap { section ->
            section.items.map {
                BrowseCategory("${it.endpoint.browseId}:${it.endpoint.params.orEmpty()}", it.title, it.stripeColor, section.title)
            }
        }.distinctBy { it.id }
    }

/** [id] is one of [browseCategories]. */
@Throws(Throwable::class)
suspend fun category(id: String): List<Shelf> =
    if (sampleMode) {
        sample { category(id) }
    } else {
        loaded {
            YouTubeBrowseStateHolder(it, PlatformContext.INSTANCE, id.substringBefore(':'), id.substringAfter(':', "").ifEmpty { null })
        }.result.value.orLoadFailure().items.map { section ->
            val items = section.items.toItems()
            Shelf(section.title.orEmpty(), items, items.shelfStyle())
        }
    }

/**
 * What YouTube Music lists as new: a featured release and new music videos. Its albums list
 * (FEmusic_new_releases_albums) now answers "not found". Not called newReleases: Objective-C gives "new…" methods a meaning.
 */
@Throws(Throwable::class)
suspend fun releaseShelves(): List<Shelf> =
    if (sampleMode) {
        sample { home().filter { it.items.isNotEmpty() } }
    } else {
        category("FEmusic_new_releases:").filter { it.items.isNotEmpty() }
    }

data class ChartsState(
    val shelves: List<Shelf> = emptyList(),
    val isLoading: Boolean = true,
    /** Set when nothing could be loaded; there are no shelves then. */
    val error: String? = null,
)

class ChartsModel : ScreenModel() {
    private val holder: ChartsStateHolder? = if (SampleMode.isEnabled) null else ChartsStateHolder(scope)

    private val _state = MutableStateFlow(ChartsState())
    val state: StateFlow<ChartsState> = _state.asStateFlow()

    init {
        if (holder == null) {
            scope.launch {
                delay(200)
                _state.value = ChartsState(SampleData.home().filter { it.items.isNotEmpty() }, isLoading = false)
            }
        } else {
            scope.launch {
                combine(holder.chartsPage, holder.error) { page, error ->
                    ChartsState(
                        shelves = page?.sections.orEmpty().map { section ->
                            val items = section.items.toItems()
                            Shelf(section.title, items, items.shelfStyle())
                        },
                        isLoading = page == null && error == null,
                        error = if (page == null && error != null) loadFailureText() else null,
                    )
                }.collect { _state.value = it }
            }
            holder.loadCharts()
        }
    }

    /** Asks again after a failure. */
    fun reload() {
        holder?.loadCharts()
    }

    /** Asks for the next chart sections; nothing happens when there are none. */
    fun loadMore() {
        holder?.loadMore()
    }
}
