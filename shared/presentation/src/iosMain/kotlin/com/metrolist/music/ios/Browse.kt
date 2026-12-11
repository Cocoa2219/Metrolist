package com.metrolist.music.ios

import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.AlbumItem
import com.metrolist.innertube.models.ArtistItem
import com.metrolist.innertube.models.EpisodeItem
import com.metrolist.innertube.models.PlaylistItem
import com.metrolist.innertube.models.PodcastItem
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.YTItem
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.playback.SampleMode
import com.metrolist.music.ui.utils.resize
import com.metrolist.music.viewmodels.MoodAndGenresStateHolder
import com.metrolist.music.viewmodels.YouTubeBrowseStateHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

// ponytail: flat browse models for the SwiftUI screens, loaded by plain suspend calls;
// the calls move onto the shared:presentation state holders (see loaded) as those are ported.
// With SampleMode on every call answers from SampleData; the library and lyrics calls have no
// live implementation yet and are empty with it off.

enum class ItemKind { SONG, ALBUM, ARTIST, PLAYLIST, OTHER }

data class Item(
    val id: String,
    val kind: ItemKind,
    val title: String,
    val subtitle: String?,
    val thumbnail: String?,
    val isExplicit: Boolean,
    val durationSeconds: Int = 0,
    val artist: String? = null,
    val artistId: String? = null,
    val album: String? = null,
    val albumId: String? = null,
    val year: Int? = null,
    /** A short line shown above a top-pick card ("Made for you"). */
    val caption: String? = null,
    /** The full song a live item was made from, so that queueing it keeps every artist and the video flags. */
    val metadata: MediaMetadata? = null,
)

enum class ShelfStyle {
    /** A horizontal row of square (circular for artists) cards. */
    CARDS,

    /** A horizontal row of tall cards with a coloured footer. */
    TOP_PICKS,

    /** Song rows. */
    SONGS,
}

data class Shelf(val title: String, val items: List<Item>, val style: ShelfStyle = ShelfStyle.CARDS)

data class Detail(
    val title: String,
    val subtitle: String?,
    val thumbnail: String?,
    val tracks: List<Item>,
    val shelves: List<Shelf>,
    val id: String = "",
    val kind: ItemKind = ItemKind.OTHER,
    val artist: String? = null,
    val artistId: String? = null,
    val year: Int? = null,
    val genre: String? = null,
    val about: String? = null,
    val isExplicit: Boolean = false,
    /** Albums only, already formatted for display ("17 May 2013"). */
    val releaseDate: String? = null,
    val label: String? = null,
) {
    val trackCount: Int get() = tracks.size
    val durationSeconds: Int get() = tracks.sumOf { it.durationSeconds }

    /** The page as an item, for menus and actions that take one. */
    fun asItem(): Item =
        Item(id, kind, title, artist ?: subtitle, thumbnail, isExplicit, durationSeconds, artist, artistId, year = year)
}

enum class LibraryKind { PLAYLISTS, ARTISTS, ALBUMS, SONGS, DOWNLOADED, HISTORY }

data class LibraryOverview(val pinned: List<Item>, val recentlyAdded: List<Item>)

data class LyricLine(val startSeconds: Double, val text: String)

data class BrowseCategory(val id: String, val title: String, val colorHex: Long)

/** The playlist id of the user's liked songs; it has no artwork of its own. */
const val LIKED_SONGS_ID = "liked"

private val DEEZER_SIZE = Regex("/\\d+x\\d+-")
private val ARTWORK_SIZES = listOf(120, 250, 500, 1200)

/** [url] at the smallest available size that covers [pixels] (a square edge in device pixels). */
fun artworkUrl(url: String?, pixels: Int): String? {
    if (url == null) return null
    val size = ARTWORK_SIZES.firstOrNull { it >= pixels } ?: ARTWORK_SIZES.last()
    return if ("dzcdn.net" in url) url.replace(DEEZER_SIZE, "/${size}x$size-") else url.resize(size, size)
}

fun isSampleMode(): Boolean = SampleMode.isEnabled

/** Also stops playback: the queue belongs to the mode it was built in. */
fun setSampleMode(enabled: Boolean) {
    SampleMode.isEnabled = enabled
}

private fun YTItem.toItem(): Item =
    when (this) {
        is SongItem ->
            Item(
                id, ItemKind.SONG, title, artists.joinToString { it.name }.ifEmpty { null }, thumbnail, explicit,
                durationSeconds = duration ?: 0,
                artist = artists.firstOrNull()?.name,
                artistId = artists.firstOrNull()?.id,
                album = album?.name,
                albumId = album?.id,
                metadata = toMediaMetadata(),
            )
        is AlbumItem ->
            Item(
                id, ItemKind.ALBUM, title,
                listOfNotNull(artists?.joinToString { it.name }, year?.toString()).joinToString(" • ").ifEmpty { null },
                thumbnail, explicit,
                artist = artists?.firstOrNull()?.name,
                artistId = artists?.firstOrNull()?.id,
                year = year,
            )
        is ArtistItem -> Item(id, ItemKind.ARTIST, title, null, thumbnail, explicit)
        is PlaylistItem -> Item(id, ItemKind.PLAYLIST, title, author?.name ?: songCountText, thumbnail, explicit)
        is PodcastItem -> Item(id, ItemKind.OTHER, title, author?.name, thumbnail, explicit)
        is EpisodeItem -> Item(id, ItemKind.OTHER, title, author?.name, thumbnail, explicit)
    }

private fun List<YTItem>.toItems() = map { it.toItem() }

private fun List<Item>.shelfStyle() = if (isNotEmpty() && all { it.kind == ItemKind.SONG }) ShelfStyle.SONGS else ShelfStyle.CARDS

/** Sample answers arrive after a short pause so that loading states can be seen. */
private suspend fun <T> sample(answer: SampleData.() -> T): T {
    delay(200)
    return SampleData.answer()
}

private val sampleMode get() = SampleMode.isEnabled

@Throws(Throwable::class)
suspend fun home(): List<Shelf> =
    if (sampleMode) {
        sample { home() }
    } else {
        YouTube.home().getOrThrow().sections.map { section ->
            val items = section.items.toItems()
            Shelf(section.title, items, items.shelfStyle())
        }
    }

/** Shelves per result type: a top result, then songs, albums, artists and playlists. */
@Throws(Throwable::class)
suspend fun search(query: String): List<Shelf> =
    if (sampleMode) {
        sample { search(query) }
    } else {
        YouTube.searchSummary(query).getOrThrow().summaries.map { Shelf(it.title, it.items.toItems(), ShelfStyle.SONGS) }
    }

@Throws(Throwable::class)
suspend fun searchSuggestions(query: String): List<String> =
    if (sampleMode) {
        delay(80)
        SampleData.searchSuggestions(query)
    } else {
        YouTube.searchSuggestions(query).getOrThrow().queries
    }

@Throws(Throwable::class)
suspend fun album(browseId: String): Detail {
    if (sampleMode) return sample { album(browseId) }
    val page = YouTube.album(browseId).getOrThrow()
    val album = page.album.toItem()
    return Detail(
        title = album.title,
        subtitle = album.subtitle,
        thumbnail = album.thumbnail,
        tracks = page.songs.toItems(),
        shelves = emptyList(),
        id = browseId,
        kind = ItemKind.ALBUM,
        artist = album.artist,
        artistId = album.artistId,
        year = album.year,
        isExplicit = album.isExplicit,
    )
}

@Throws(Throwable::class)
suspend fun artist(browseId: String): Detail {
    if (sampleMode) return sample { artist(browseId) }
    val page = YouTube.artist(browseId).getOrThrow()
    val sections = page.sections.map { it.title to it.items.toItems() }
    // The first all-songs section is the artist's top songs; the page shows it as a track list.
    val topSongs = sections.firstOrNull { (_, items) -> items.shelfStyle() == ShelfStyle.SONGS }
    return Detail(
        title = page.artist.title,
        subtitle = page.subscriberCountText,
        thumbnail = page.artist.thumbnail,
        tracks = topSongs?.second.orEmpty(),
        shelves = sections.filter { it !== topSongs }.map { (title, items) -> Shelf(title, items, items.shelfStyle()) },
        id = browseId,
        kind = ItemKind.ARTIST,
        about = page.description,
    )
}

@Throws(Throwable::class)
suspend fun playlist(playlistId: String): Detail {
    if (sampleMode) return sample { playlist(playlistId) }
    val page = YouTube.playlist(playlistId).getOrThrow()
    val playlist = page.playlist.toItem()
    return Detail(
        title = playlist.title,
        subtitle = playlist.subtitle,
        thumbnail = playlist.thumbnail,
        tracks = page.songs.toItems(),
        shelves = emptyList(),
        id = playlistId,
        kind = ItemKind.PLAYLIST,
        artist = page.playlist.author?.name,
        about = page.playlist.description,
    )
}

/** The songs an item stands for: itself, an album's or playlist's tracks, or an artist's top songs. */
@Throws(Throwable::class)
suspend fun tracksOf(item: Item): List<Item> =
    when (item.kind) {
        ItemKind.SONG -> listOf(item)
        ItemKind.ALBUM -> album(item.id).tracks
        ItemKind.PLAYLIST -> playlist(item.id).tracks
        ItemKind.ARTIST -> artist(item.id).tracks
        ItemKind.OTHER -> emptyList()
    }

/**
 * A shared state holder loaded to completion: Swift keeps calling plain suspend functions and gets
 * the flat models, the holder's own launches run inside the call and are cancelled with it.
 */
private suspend fun <H> loaded(create: (CoroutineScope) -> H): H = coroutineScope { create(this) }

/** Empty when loading failed; the id carries the params because the moods share one browse id. */
@Throws(Throwable::class)
suspend fun browseCategories(): List<BrowseCategory> =
    if (sampleMode) {
        sample { categories() }
    } else {
        loaded(::MoodAndGenresStateHolder).moodAndGenres.value.orEmpty().flatMap { it.items }.map {
            BrowseCategory("${it.endpoint.browseId}:${it.endpoint.params.orEmpty()}", it.title, it.stripeColor)
        }.distinctBy { it.id }
    }

/** Empty when loading failed; [id] is one of [browseCategories]. */
@Throws(Throwable::class)
suspend fun category(id: String): List<Shelf> =
    if (sampleMode) {
        sample { category(id) }
    } else {
        loaded {
            YouTubeBrowseStateHolder(it, PlatformContext.INSTANCE, id.substringBefore(':'), id.substringAfter(':', "").ifEmpty { null })
        }.result.value?.items.orEmpty().map { section ->
            val items = section.items.toItems()
            Shelf(section.title.orEmpty(), items, items.shelfStyle())
        }
    }

/** Most recent first. */
@Throws(Throwable::class)
suspend fun recentSearches(): List<Item> = if (sampleMode) SampleData.recentSearches.toList() else emptyList()

fun rememberSearch(item: Item) {
    if (sampleMode) SampleData.rememberSearch(item)
}

fun clearRecentSearches() {
    if (sampleMode) SampleData.recentSearches.clear()
}

@Throws(Throwable::class)
suspend fun libraryOverview(): LibraryOverview =
    if (sampleMode) sample { libraryOverview() } else LibraryOverview(emptyList(), emptyList())

/** SONGS are the liked songs, newest first; HISTORY is most recent first. */
@Throws(Throwable::class)
suspend fun libraryItems(kind: LibraryKind): List<Item> = if (sampleMode) sample { libraryItems(kind) } else emptyList()

@Throws(Throwable::class)
suspend fun searchLibrary(query: String): List<Item> = if (sampleMode) sample { searchLibrary(query) } else emptyList()

/** The new playlist, or null when playlists cannot be created (sample mode off). */
@Throws(Throwable::class)
suspend fun createPlaylist(name: String): Item? = if (sampleMode) sample { createPlaylist(name) } else null

@Throws(Throwable::class)
suspend fun addToPlaylist(playlistId: String, songs: List<Item>) {
    if (sampleMode) SampleData.addToPlaylist(playlistId, songs)
}

/** Time-synced lines in playback order; empty when the track has none. */
@Throws(Throwable::class)
suspend fun lyrics(trackId: String): List<LyricLine> = if (sampleMode) sample { lyrics(trackId) } else emptyList()
