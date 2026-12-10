package com.metrolist.music.ios

import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.AlbumItem
import com.metrolist.innertube.models.ArtistItem
import com.metrolist.innertube.models.EpisodeItem
import com.metrolist.innertube.models.PlaylistItem
import com.metrolist.innertube.models.PodcastItem
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.YTItem

// ponytail: flat browse models for the SwiftUI screens, loaded by plain suspend calls;
// they move behind shared:presentation state holders once those exist.

enum class ItemKind { SONG, ALBUM, ARTIST, PLAYLIST, OTHER }

data class Item(
    val id: String,
    val kind: ItemKind,
    val title: String,
    val subtitle: String?,
    val thumbnail: String?,
    val isExplicit: Boolean,
)

data class Shelf(val title: String, val items: List<Item>)

data class Detail(
    val title: String,
    val subtitle: String?,
    val thumbnail: String?,
    val tracks: List<Item>,
    val shelves: List<Shelf>,
)

private fun YTItem.toItem(): Item {
    val (kind, subtitle) =
        when (this) {
            is SongItem -> ItemKind.SONG to artists.joinToString { it.name }
            is AlbumItem -> ItemKind.ALBUM to listOfNotNull(artists?.joinToString { it.name }, year?.toString()).joinToString(" • ")
            is ArtistItem -> ItemKind.ARTIST to null
            is PlaylistItem -> ItemKind.PLAYLIST to (author?.name ?: songCountText)
            is PodcastItem -> ItemKind.OTHER to author?.name
            is EpisodeItem -> ItemKind.OTHER to author?.name
        }
    return Item(id, kind, title, subtitle?.ifEmpty { null }, thumbnail, explicit)
}

private fun List<YTItem>.toItems() = map { it.toItem() }

@Throws(Throwable::class)
suspend fun home(): List<Shelf> =
    YouTube.home().getOrThrow().sections.map { Shelf(it.title, it.items.toItems()) }

@Throws(Throwable::class)
suspend fun search(query: String): List<Shelf> =
    YouTube.searchSummary(query).getOrThrow().summaries.map { Shelf(it.title, it.items.toItems()) }

@Throws(Throwable::class)
suspend fun searchSuggestions(query: String): List<String> =
    YouTube.searchSuggestions(query).getOrThrow().queries

@Throws(Throwable::class)
suspend fun album(browseId: String): Detail {
    val page = YouTube.album(browseId).getOrThrow()
    val album = page.album.toItem()
    return Detail(
        title = album.title,
        subtitle = album.subtitle,
        thumbnail = album.thumbnail,
        tracks = page.songs.toItems(),
        shelves = emptyList(),
    )
}

@Throws(Throwable::class)
suspend fun artist(browseId: String): Detail {
    val page = YouTube.artist(browseId).getOrThrow()
    return Detail(
        title = page.artist.title,
        subtitle = page.subscriberCountText,
        thumbnail = page.artist.thumbnail,
        tracks = emptyList(),
        shelves = page.sections.map { Shelf(it.title, it.items.toItems()) },
    )
}

@Throws(Throwable::class)
suspend fun playlist(playlistId: String): Detail {
    val page = YouTube.playlist(playlistId).getOrThrow()
    val playlist = page.playlist.toItem()
    return Detail(
        title = playlist.title,
        subtitle = playlist.subtitle,
        thumbnail = playlist.thumbnail,
        tracks = page.songs.toItems(),
        shelves = emptyList(),
    )
}
