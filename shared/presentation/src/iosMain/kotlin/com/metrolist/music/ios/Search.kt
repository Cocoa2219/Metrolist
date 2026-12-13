@file:OptIn(ExperimentalForeignApi::class)

package com.metrolist.music.ios

import co.touchlab.kermit.Logger
import com.metrolist.innertube.YouTube
import com.metrolist.music.constants.PauseSearchHistoryKey
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.appSupportDirectory
import com.metrolist.music.core.localizedString
import com.metrolist.music.db.entities.SearchHistory
import com.metrolist.music.playback.SampleMode
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.get
import com.metrolist.music.viewmodels.LocalFilter
import com.metrolist.music.viewmodels.LocalSearchStateHolder
import com.metrolist.music.viewmodels.OnlineSearchStateHolder
import com.metrolist.music.viewmodels.OnlineSearchSuggestionStateHolder
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

/** A result type chip; no filter is "All". */
enum class SearchResultFilter { SONGS, VIDEOS, ALBUMS, ARTISTS, PLAYLISTS }

/** What the Search tab shows results for. */
data class SearchRequest(
    /** Trimmed; empty for no search. */
    val text: String = "",
    /** Confirmed with the return key or by picking a completion, as opposed to still being typed. */
    val isCommitted: Boolean = false,
    /** Only for a confirmed text outside the library; null is everything. */
    val filter: SearchResultFilter? = null,
    val inLibrary: Boolean = false,
)

data class SearchState(
    /** What the lists answer; while [isLoading] that is the request before the one being looked up. */
    val request: SearchRequest = SearchRequest(),
    /** While typing: completions of the text. */
    val suggestions: List<String> = emptyList(),
    /** While typing: earlier queries that match the text. */
    val history: List<String> = emptyList(),
    /** While typing: items offered next to the completions, or the item a pasted link points to. */
    val suggestedItems: List<Item> = emptyList(),
    /** The summary of a confirmed query, one shelf per result type. */
    val shelves: List<Shelf> = emptyList(),
    /** The results of a confirmed query for the chosen filter. */
    val filtered: List<Item> = emptyList(),
    /** [SearchModel.loadMore] has another page of [filtered] to fetch. */
    val hasMore: Boolean = false,
    /** The library's matches; while typing only the first few, next to the completions. */
    val libraryHits: List<Item> = emptyList(),
    /** The lists are still those of the request before this one. */
    val isLoading: Boolean = false,
    val error: String? = null,
)

/**
 * The Search tab on the shared search holders: completions while typing, the summary and the
 * filtered pages of a confirmed query, or the library. With SampleMode on it answers from SampleData.
 */
class SearchModel : ScreenModel() {
    private class Online(val holder: OnlineSearchStateHolder, val scope: CoroutineScope)

    /** The request and the number of retries, which makes a repeated request a new value. */
    private val asked = MutableStateFlow(SearchRequest() to 0)
    private val _state = MutableStateFlow(SearchState())
    val state: StateFlow<SearchState> = _state.asStateFlow()

    private val context get() = PlatformContext.INSTANCE
    private val suggestionHolder by lazy { OnlineSearchSuggestionStateHolder(scope, context, SharedDependencies.database) }

    private var online: Online? = null
    private var local: List<LocalSearchStateHolder>? = null

    /** The library matches shown while typing, apart from [local], which only the library scope uses. */
    private var typingLibrary: LocalSearchStateHolder? = null
    private var previous = SearchRequest()

    init {
        scope.launch {
            asked.collectLatest { (next, _) ->
                try {
                    run(next)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Logger.e(e, "SearchModel") { "The search failed" }
                    _state.value = SearchState(next, error = failureMessage())
                }
            }
        }
    }

    /** Looks [request] up; the answer arrives through [state]. A newly confirmed text joins the search history. */
    fun search(request: SearchRequest) {
        val before = asked.value.first
        asked.update { request to it.second }
        val isNewQuery = request.isCommitted && (!before.isCommitted || before.text != request.text)
        if (!isNewQuery || request.text.isEmpty() || SampleMode.isEnabled) return
        scope.launch {
            runCatching {
                if (context.dataStore.data.first()[PauseSearchHistoryKey] != true) {
                    SharedDependencies.database.insert(SearchHistory(query = request.text))
                }
            }.onFailure { Logger.e(it, "SearchModel") { "The query could not be stored" } }
        }
    }

    /** Runs the request on screen again after it failed. */
    fun retry() = asked.update { it.first to it.second + 1 }

    /** Asks for the next page of the filtered results; nothing happens when there is none. */
    fun loadMore() {
        val state = _state.value
        val holder = online?.holder ?: return
        if (!state.hasMore) return
        // The holder pages only the filter it is on. The last filter's rows are at the bottom of the list,
        // so Playlists pages community first and featured once community has run out.
        state.request.filter.youTubeFilters().lastOrNull { holder.viewStateMap.value[it.value]?.continuation != null }?.let { filter ->
            holder.filter.value = filter
            holder.loadMore()
        }
    }

    private suspend fun run(request: SearchRequest) {
        val before = previous
        previous = request
        if (!request.inLibrary || request.text.isEmpty()) local?.forEach { it.query.value = "" }
        if (request.inLibrary || request.isCommitted || request.text.isEmpty()) typingLibrary?.query?.value = ""
        if (request.text.isEmpty()) {
            _state.value = SearchState()
            return
        }
        // What is on screen stays until the answer is in, except across the two scopes.
        _state.update { if (before.inLibrary == request.inLibrary) it.copy(isLoading = true, error = null) else SearchState(isLoading = true) }
        when {
            SampleMode.isEnabled -> sample(request, before)
            request.inLibrary -> library(request)
            request.isCommitted -> results(request)
            else -> completions(request)
        }
    }

    private suspend fun sample(request: SearchRequest, before: SearchRequest) {
        // A chip only picks from the results that are already there.
        val isFilterChange = before.copy(filter = request.filter) == request
        if (!request.isCommitted) delay(TYPING_PAUSE)
        if (request.inLibrary) {
            delay(SAMPLE_PAUSE)
            _state.value = SearchState(request, libraryHits = SampleData.searchLibrary(request.text))
            return
        }
        if (!request.isCommitted) {
            delay(SAMPLE_SUGGESTION_PAUSE)
            _state.update {
                it.copy(
                    suggestions = SampleData.searchSuggestions(request.text),
                    libraryHits = SampleData.searchLibrary(request.text).take(TYPING_LIBRARY_HITS),
                )
            }
        }
        if (!isFilterChange) delay(SAMPLE_PAUSE)
        val shelves = SampleData.search(request.text)
        val filtered =
            request.filter?.let { filter -> shelves.flatMap { it.items }.filter { filter.accepts(it) }.distinctBy { it.id } }.orEmpty()
        _state.update {
            SearchState(
                request,
                suggestions = it.suggestions,
                shelves = shelves,
                filtered = filtered,
                libraryHits = if (request.isCommitted) emptyList() else it.libraryHits,
            )
        }
    }

    private suspend fun completions(request: SearchRequest) {
        delay(TYPING_PAUSE)
        suggestionHolder.query.value = request.text
        val typing = typingLibrary ?: LocalSearchStateHolder(scope, context, SharedDependencies.database).also { typingLibrary = it }
        typing.query.value = request.text
        // The library answers at once; the completions, from the network, do not hold it back.
        combine(suggestionHolder.viewState, typing.result) { view, library ->
            val hits =
                library.takeIf { it.query == request.text }?.map?.values?.flatten()?.take(TYPING_LIBRARY_HITS)?.map { it.toItem() }
            val current = _state.value
            if (view.query == request.text) {
                SearchState(
                    request = request,
                    suggestions = view.suggestions,
                    history = view.history.map { it.query },
                    suggestedItems = view.items.toItems(),
                    libraryHits = hits ?: current.libraryHits,
                )
            } else {
                current.copy(libraryHits = hits ?: current.libraryHits)
            }
        }.collect { _state.value = it }
    }

    private suspend fun results(request: SearchRequest) {
        val holder = onlineHolder(request.text)
        val filters = request.filter.youTubeFilters()
        val settled = MutableStateFlow(false)
        coroutineScope {
            launch {
                // The holder loads one filter at a time; Playlists is two of them, one after the other.
                (filters.ifEmpty { listOf(null) }).forEach { filter ->
                    holder.filter.value = filter
                    combine(holder.summaryPage, holder.viewStateMap, holder.error) { summary, pages, error ->
                        error != null || if (filter == null) summary != null else filter.value in pages
                    }.first { it }
                }
                settled.value = true
            }
            combine(holder.summaryPage, holder.viewStateMap, holder.error, settled) { summary, pages, error, isSettled ->
                val shelves = summary?.summaries.orEmpty().map { Shelf(it.title, it.items.toItems(), ShelfStyle.SONGS) }
                val loaded = filters.mapNotNull { pages[it.value] }
                val isMissing = if (filters.isEmpty()) summary == null else loaded.isEmpty()
                SearchState(
                    request = request,
                    shelves = shelves,
                    filtered = loaded.flatMap { it.items }.toItems().distinctBy { it.id },
                    hasMore = isSettled && filters.any { pages[it.value]?.continuation != null },
                    isLoading = !isSettled,
                    error = if (isSettled && isMissing && error != null) failureMessage() else null,
                )
            }.collect { _state.value = it }
        }
    }

    /** The holder of [query]; a new one for another query or after a failure, since a holder never retries. */
    private fun onlineHolder(query: String): OnlineSearchStateHolder {
        online?.takeIf { it.holder.query == query && it.holder.error.value == null }?.let { return it.holder }
        online?.scope?.cancel()
        val holderScope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job))
        return OnlineSearchStateHolder(holderScope, context, query).also { online = Online(it, holderScope) }
    }

    private suspend fun library(request: SearchRequest) {
        if (!request.isCommitted) delay(TYPING_PAUSE)
        // The holder's own "all" is a preview of three per type, so each type gets a holder of its own.
        val holders =
            local ?: listOf(LocalFilter.SONG, LocalFilter.ALBUM, LocalFilter.ARTIST, LocalFilter.PLAYLIST).map { filter ->
                LocalSearchStateHolder(scope, context, SharedDependencies.database).also { it.filter.value = filter }
            }.also { local = it }
        holders.forEach { it.query.value = request.text }
        combine(holders.map { it.result }) { it.toList() }.filter { results -> results.all { it.query == request.text } }.collect { results ->
            _state.value =
                SearchState(
                    request = request,
                    libraryHits = results.flatMap { result -> result.map.values.flatten().take(LIBRARY_HITS_PER_TYPE) }.map { it.toItem() },
                )
        }
    }

    private fun failureMessage(): String {
        val isOnline = runCatching { SharedDependencies.networkConnectivity.isCurrentlyConnected() }.getOrDefault(true)
        return localizedString(if (isOnline) "error_unknown" else "error_no_internet")
    }

    private companion object {
        const val TYPING_PAUSE = 250L
        const val SAMPLE_PAUSE = 200L
        const val SAMPLE_SUGGESTION_PAUSE = 80L

        /** The rows are not lazy on screen. */
        const val LIBRARY_HITS_PER_TYPE = 50
        const val TYPING_LIBRARY_HITS = 3
    }
}

private fun SearchResultFilter?.youTubeFilters(): List<YouTube.SearchFilter> =
    when (this) {
        null -> emptyList()
        SearchResultFilter.SONGS -> listOf(YouTube.SearchFilter.FILTER_SONG)
        SearchResultFilter.VIDEOS -> listOf(YouTube.SearchFilter.FILTER_VIDEO)
        SearchResultFilter.ALBUMS -> listOf(YouTube.SearchFilter.FILTER_ALBUM)
        SearchResultFilter.ARTISTS -> listOf(YouTube.SearchFilter.FILTER_ARTIST)
        SearchResultFilter.PLAYLISTS -> listOf(YouTube.SearchFilter.FILTER_FEATURED_PLAYLIST, YouTube.SearchFilter.FILTER_COMMUNITY_PLAYLIST)
    }

private fun SearchResultFilter.accepts(item: Item): Boolean =
    when (this) {
        SearchResultFilter.SONGS -> item.kind == ItemKind.SONG && !item.isVideo
        SearchResultFilter.VIDEOS -> item.kind == ItemKind.SONG && item.isVideo
        SearchResultFilter.ALBUMS -> item.kind == ItemKind.ALBUM
        SearchResultFilter.ARTISTS -> item.kind == ItemKind.ARTIST
        SearchResultFilter.PLAYLISTS -> item.kind == ItemKind.PLAYLIST
    }

// The items opened from a search, most recent first. Android keeps the queries instead; the items
// are an iOS file in Application Support. Main thread only.

private const val RECENTS_LIMIT = 20
private val recentsJson = Json { ignoreUnknownKeys = true }
private val recentsPath get() = "${appSupportDirectory()}/recent_searches.json"
private var recents: List<Item>? = null

private fun storedRecents(): List<Item> =
    recents ?: runCatching {
        NSString.stringWithContentsOfFile(recentsPath, encoding = NSUTF8StringEncoding, error = null)
            ?.let { recentsJson.decodeFromString<List<Item>>(it) }
    }.getOrNull().orEmpty().also { recents = it }

/** Most recent first. */
@Throws(Throwable::class)
suspend fun recentSearches(): List<Item> = if (SampleMode.isEnabled) SampleData.recentSearches.toList() else storedRecents()

/** Nothing is kept while the search history is paused. */
fun rememberSearch(item: Item) {
    if (SampleMode.isEnabled) return SampleData.rememberSearch(item)
    runCatching {
        if (PlatformContext.INSTANCE.dataStore.get(PauseSearchHistoryKey, false)) return
        val items = (listOf(item) + storedRecents().filter { it.id != item.id }).take(RECENTS_LIMIT)
        recents = items
        @Suppress("CAST_NEVER_SUCCEEDS")
        (recentsJson.encodeToString(items) as NSString).writeToFile(recentsPath, atomically = true, encoding = NSUTF8StringEncoding, error = null)
    }.onFailure { Logger.e(it, "Search") { "The opened item could not be stored" } }
}

/** Forgets one earlier query; the completions that list it update by themselves. */
fun forgetSearch(query: String) {
    if (SampleMode.isEnabled) return
    runCatching {
        SharedDependencies.database.query {
            searchHistory(query).first().filter { it.query == query }.forEach { delete(it) }
        }
    }.onFailure { Logger.e(it, "Search") { "The query could not be forgotten" } }
}

/** Also forgets the stored queries. */
fun clearRecentSearches() {
    if (SampleMode.isEnabled) return SampleData.recentSearches.clear()
    recents = emptyList()
    NSFileManager.defaultManager.removeItemAtPath(recentsPath, error = null)
    runCatching { SharedDependencies.database.query { clearSearchHistory() } }
        .onFailure { Logger.e(it, "Search") { "The search history could not be cleared" } }
}
