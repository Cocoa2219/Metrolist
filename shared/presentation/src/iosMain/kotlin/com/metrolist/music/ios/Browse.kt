package com.metrolist.music.ios

import com.metrolist.innertube.models.AlbumItem
import com.metrolist.innertube.models.ArtistItem
import com.metrolist.innertube.models.EpisodeItem
import com.metrolist.innertube.models.PlaylistItem
import com.metrolist.innertube.models.PodcastItem
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.YTItem
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.ui.utils.resize
import com.metrolist.music.utils.higherResThumbnailCandidates
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask

// ponytail: flat browse models for the SwiftUI screens, loaded by plain suspend calls;
// the calls move onto the shared:presentation state holders as those are ported (Detail.kt, Explore.kt, Library.kt).

enum class ItemKind { SONG, ALBUM, ARTIST, PLAYLIST, OTHER }

@Serializable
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
    @Transient val metadata: MediaMetadata? = null,
    /** A song that is a music video. */
    val isVideo: Boolean = false,
    /** A playlist of the user's own: deleted from its page, never liked or unliked. */
    val isEditable: Boolean = false,
    /** Every artist of a song or album that has a page; [artistId] is the first of them. */
    val artists: List<ArtistRef> = emptyList(),
    /** A library playlist's YouTube id, when it has one; [id] is then the database's. */
    val browseId: String? = null,
) {
    /** The names of all its artists, with a page or without. */
    val artistNames: List<String>
        get() = metadata?.artists?.map { it.name } ?: artists.map { it.name }.ifEmpty { listOfNotNull(artist) }
}

@Serializable
data class ArtistRef(val id: String, val name: String)

enum class ShelfStyle {
    /** A horizontal row of square (circular for artists) cards. */
    CARDS,

    /** A horizontal row of tall cards with a coloured footer. */
    TOP_PICKS,

    /** Song rows. */
    SONGS,
}

data class Shelf(
    val title: String,
    val items: List<Item>,
    val style: ShelfStyle = ShelfStyle.CARDS,
    /** Where "see all" continues past [items], as [ArtistItemsModel] takes it; null when [items] is everything. */
    val moreEndpoint: String? = null,
    /** The small line above the title ("Similar to"), when there is one. */
    val label: String? = null,
    /** The picture beside the title, when there is one; round for an artist. */
    val thumbnail: String? = null,
    val isThumbnailRound: Boolean = false,
    /** What the screens tell the shelf by while its place or items change; unique among the home's shelves. */
    val key: String = moreEndpoint ?: listOfNotNull(label, title).joinToString("|"),
)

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
    /** Artists only: where "see all" continues past [tracks], as [ArtistItemsModel] takes it. */
    val tracksMoreEndpoint: String? = null,
    /** A playlist of the user's own, which can be renamed and deleted. */
    val isEditable: Boolean = false,
    /** A library playlist's YouTube id, when it has one. */
    val browseId: String? = null,
    /** A playlist of the user's own: the place of each of [tracks] in the playlist's own order, which a sort or hidden videos can make differ from the row. */
    val trackPositions: List<Int> = emptyList(),
    /** Artists only: with no online page [tracks] are the library's songs of the artist, not its top songs. */
    val tracksFromLibrary: Boolean = false,
) {
    val trackCount: Int get() = tracks.size
    val durationSeconds: Int get() = tracks.sumOf { it.durationSeconds }

    /** The page as an item, for menus and actions that take one. */
    fun asItem(): Item =
        Item(id, kind, title, artist ?: subtitle, thumbnail, isExplicit, durationSeconds, artist, artistId, year = year, isEditable = isEditable, browseId = browseId)
}

enum class LibraryKind { PLAYLISTS, ARTISTS, ALBUMS, SONGS, DOWNLOADED, HISTORY }

data class LibraryOverview(val pinned: List<Item>, val recentlyAdded: List<Item>)

/**
 * A timed word of a [LyricLine]. [text] ends with the space that follows the word, if there is one.
 * [phonetic] is its caption while romanization is shown: the source's own, or the phonetics engine's.
 */
data class LyricWord(val text: String, val startSeconds: Double, val endSeconds: Double, val phonetic: String? = null)

/** The hiragana [reading] shown over [start] until [end] of a line's text, counted in UTF-16 units. */
data class LyricRuby(val start: Int, val end: Int, val reading: String)

/**
 * [words] is empty when the lyrics are only timed by line; otherwise the words make up the line.
 * [endSeconds] is when the line is over, by Android's Accompanist rule: its last word's end, else the
 * next line's start (a blank line too, which is how a break is told), else five seconds on.
 * [isEnd] is a duet's second voice (agent v2). [background] holds the background vocals sung with a
 * line with words, as written (Accompanist strips their parentheses when it draws them).
 * [translation] and [romanization] are the ones the lyrics source supplied, if any. [furigana] reads
 * the kanji of the words joined, or of [text] without words.
 */
data class LyricLine(
    val startSeconds: Double,
    val text: String,
    val words: List<LyricWord> = emptyList(),
    val endSeconds: Double = startSeconds,
    val isEnd: Boolean = false,
    val background: List<LyricLine> = emptyList(),
    val translation: String? = null,
    val romanization: String? = null,
    val furigana: List<LyricRuby> = emptyList(),
)

/** [section] is the title of the group it is listed under ("Moods & moments", "Genres"). */
data class BrowseCategory(val id: String, val title: String, val colorHex: Long, val section: String = "")

/** The playlist id of the user's liked songs; it has no artwork of its own. */
const val LIKED_SONGS_ID = "liked"

/** What a podcast's id starts with; the rest is the id of its playlist. */
internal const val PODCAST_ID_PREFIX = "MPSP"

private val ARTWORK_SIZES = listOf(120, 250, 500, 1200)

/** The documents folder PlaylistDetailsSheet.coversFolder writes the covers chosen on this device to. */
private const val PLAYLIST_COVERS_FOLDER = "PlaylistCovers"

/** [url] at the smallest available size that covers [pixels] (a square edge in device pixels). */
fun artworkUrl(url: String?, pixels: Int): String? {
    if (url == null) return null
    // A cover chosen on this device: the app's documents move when the app is updated, so only the file name is kept.
    if (url.startsWith("file:")) {
        val documents = NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, true).first() as String
        return "file://$documents/$PLAYLIST_COVERS_FOLDER/${url.substringAfterLast('/')}"
    }
    val size = ARTWORK_SIZES.firstOrNull { it >= pixels } ?: ARTWORK_SIZES.last()
    return url.resize(size, size)
}

/**
 * Where to load a music video's frame from at [widthPixels] wide, best first; never the square crop.
 * Only the last one is sure to exist, so the caller has to ask before it shows an earlier one.
 */
fun videoArtworkUrls(url: String?, widthPixels: Int): List<String> {
    if (url == null) return emptyList()
    val width = ARTWORK_SIZES.firstOrNull { it >= widthPixels } ?: ARTWORK_SIZES.last()
    return higherResThumbnailCandidates(url) + url.resize(width = width)
}

internal fun YTItem.toItem(): Item =
    when (this) {
        is SongItem -> {
            val frame = if (isVideoSong && !isEpisode && uploadEntityId == null) videoFrameUrl(id, thumbnail) else null
            Item(
                id, ItemKind.SONG, title, artists.joinToString { it.name }.ifEmpty { null }, frame ?: thumbnail, explicit,
                durationSeconds = duration ?: 0,
                artist = artists.firstOrNull()?.name,
                artistId = artists.firstOrNull()?.id,
                album = album?.name,
                albumId = album?.id,
                metadata = toMediaMetadata().let { if (frame != null) it.copy(thumbnailUrl = frame) else it },
                isVideo = isVideoSong,
                artists = artists.mapNotNull { artist -> artist.id?.let { ArtistRef(it, artist.name) } },
            )
        }
        is AlbumItem -> {
            // A related album names no artist: it has the id of one, with an empty name.
            val names = artists.orEmpty().map { it.name }.filter { it.isNotBlank() }
            Item(
                id, ItemKind.ALBUM, title,
                listOfNotNull(names.joinToString().ifEmpty { null }, year?.toString()).joinToString(" • ").ifEmpty { null },
                thumbnail, explicit,
                artist = names.firstOrNull(),
                artistId = artists?.firstOrNull()?.id,
                year = year,
                artists = artists.orEmpty().mapNotNull { artist -> artist.id?.let { ArtistRef(it, artist.name) } },
            )
        }
        is ArtistItem -> Item(id, ItemKind.ARTIST, title, null, thumbnail, explicit)
        is PlaylistItem -> Item(id, ItemKind.PLAYLIST, title, author?.name ?: songCountText, thumbnail, explicit)
        // A podcast opens as a playlist of its episodes; its id tells the two apart (PODCAST_ID_PREFIX).
        is PodcastItem -> Item(id, ItemKind.PLAYLIST, title, author?.name, thumbnail, explicit)
        // An episode plays as a song. It has no album id: the podcast it belongs to is not an album page.
        is EpisodeItem ->
            Item(
                id, ItemKind.SONG, title, author?.name, thumbnail, explicit,
                durationSeconds = duration ?: 0,
                artist = author?.name,
                artistId = author?.id,
                album = podcast?.name,
                metadata = toMediaMetadata(),
            )
    }

internal fun List<YTItem>.toItems() = map { it.toItem() }

internal fun List<Item>.shelfStyle() = if (isNotEmpty() && all { it.kind == ItemKind.SONG }) ShelfStyle.SONGS else ShelfStyle.CARDS
