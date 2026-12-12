package com.metrolist.music.ios

import com.metrolist.music.playback.IosPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.random.Random

internal class SampleArtist(val id: String, val name: String, val picture: String, val followers: String, val about: String)

internal class SampleTrack(val id: String, val title: String, val seconds: Int, val explicit: Boolean, val rank: Int)

internal class SampleAlbum(
    val id: String,
    val title: String,
    val artistId: String,
    val year: Int,
    val genre: String,
    val label: String,
    val cover: String,
    val explicit: Boolean,
    val tracks: List<SampleTrack>,
)

private class SamplePlaylist(
    val id: String,
    val title: String,
    val author: String,
    val description: String,
    val songs: MutableList<Item>,
)

/**
 * The built-in catalogue behind sample mode: every screen can be clicked through without the network
 * (artwork aside). The catalogue itself is in SampleCatalog.kt; this derives shelves, pages, search and
 * a library from it. Library edits last until the app is closed.
 */
internal object SampleData {
    private const val OWNER = "You"
    private const val EDITOR = "Metrolist"

    /** Goes up with every edit of the sample library, for the flows that show it. */
    val version = MutableStateFlow(0)

    private val artistsById = sampleArtists.associateBy { it.id }
    private val albumsById = sampleAlbums.associateBy { it.id }

    private fun SampleAlbum.artist() = artistsById.getValue(artistId)

    private fun SampleArtist.item() = Item(id, ItemKind.ARTIST, name, null, picture, false)

    private fun SampleAlbum.item(caption: String? = null) =
        Item(id, ItemKind.ALBUM, title, artist().name, cover, explicit, tracks.sumOf { it.seconds }, artist().name, artistId, year = year, caption = caption)

    private fun SampleTrack.item(album: SampleAlbum) =
        Item(id, ItemKind.SONG, title, album.artist().name, album.cover, explicit, seconds, album.artist().name, album.artistId, album.title, album.id, album.year)

    private fun SamplePlaylist.item(caption: String? = null) =
        Item(id, ItemKind.PLAYLIST, title, author, songs.firstOrNull()?.thumbnail, false, songs.sumOf { it.durationSeconds }, caption = caption)

    /** Every song, most popular first. */
    private val songs: List<Item> =
        sampleAlbums.flatMap { album -> album.tracks.map { it to album } }.sortedByDescending { it.first.rank }.map { (track, album) -> track.item(album) }

    private fun songsBy(artistName: String) = songs.filter { it.artist == artistName }

    private fun albumsBy(artistId: String) = sampleAlbums.filter { it.artistId == artistId }

    /** [perArtist] songs of each artist in turn, starting [skip] places down their popularity order. */
    private fun mix(perArtist: Int, skip: Int, vararg artists: String): MutableList<Item> {
        val perArtistSongs = artists.map { songsBy(it).drop(skip) }
        return (0 until perArtist).flatMap { round -> perArtistSongs.mapNotNull { it.getOrNull(round) } }.toMutableList()
    }

    private val playlists =
        mutableListOf(
            SamplePlaylist("pl-night", "Late Night Drive", EDITOR, "Neon-lit synths and slow-burning grooves for the road home.", mix(5, 0, "The Weeknd", "Daft Punk", "Tame Impala")),
            SamplePlaylist("pl-indie", "Indie Essentials", EDITOR, "Guitars, haze and big choruses from the last three decades of alternative music.", mix(5, 0, "Tame Impala", "Radiohead", "Lorde")),
            SamplePlaylist("pl-french", "French Touch Classics", EDITOR, "Filtered disco, vocoders and robots.", mix(14, 0, "Daft Punk")),
            SamplePlaylist("pl-hiphop", "Hip-Hop & R&B Rotation", EDITOR, "Heavy hitters and slow jams in equal measure.", mix(5, 1, "Kendrick Lamar", "Frank Ocean", "The Weeknd")),
            SamplePlaylist("pl-rock", "Rock Road Trip", EDITOR, "Windows down, volume up.", mix(7, 0, "Fleetwood Mac", "Radiohead")),
            SamplePlaylist("pl-sunday", "Sunday Morning", OWNER, "Coffee first.", mix(4, 2, "Frank Ocean", "Fleetwood Mac", "Lorde")),
            SamplePlaylist("pl-gym", "Gym", OWNER, "", mix(4, 3, "Lorde", "Kendrick Lamar", "Daft Punk", "The Weeknd")),
            SamplePlaylist("pl-rain", "Rainy Days", OWNER, "For staring out of the window.", mix(6, 4, "Radiohead", "Tame Impala", "Frank Ocean")),
        )

    private val libraryAlbums = sampleAlbums.filterIndexed { index, _ -> index % 3 != 2 }
    private val history = songs.shuffled(Random(7)).take(30)
    val recentSearches: MutableList<Item> =
        mutableListOf(sampleArtists[1].item(), songs[3], sampleAlbums[4].item(), sampleArtists[3].item(), songs[11])

    init {
        // The liked songs live in the player state, where the favourite toggles change them.
        if (IosPlayer.state.value.favouriteIds.isEmpty()) {
            IosPlayer.setFavourites(songs.filterIndexed { index, _ -> index % 6 == 0 }.map { it.id }.toSet())
        }
    }

    private fun likedSongs(): List<Item> {
        val liked = IosPlayer.state.value.favouriteIds
        return songs.filter { it.id in liked }
    }

    private fun likedPlaylist() =
        Item(LIKED_SONGS_ID, ItemKind.PLAYLIST, "Liked songs", OWNER, null, false, likedSongs().sumOf { it.durationSeconds })

    fun home(): List<Shelf> {
        val similarTo = sampleArtists[1]
        return listOf(
            Shelf(
                "Top picks for you",
                listOf(
                    playlists[0].item("Made for you"),
                    sampleAlbums[3].item("New release"),
                    playlists[1].item("Featuring ${sampleArtists[2].name}"),
                    sampleAlbums[9].item("Because you like ${sampleArtists[4].name}"),
                    playlists[3].item("Made for you"),
                    sampleAlbums[0].item("Listen again"),
                ),
                ShelfStyle.TOP_PICKS,
            ),
            Shelf("Quick picks", songs.shuffled(Random(3)).take(12), ShelfStyle.SONGS),
            Shelf("Keep listening", listOf(sampleAlbums[2].item(), playlists[5].item(), sampleAlbums[6].item(), sampleAlbums[11].item(), playlists[2].item(), sampleAlbums[8].item(), sampleAlbums[5].item())),
            Shelf(
                similarTo.name,
                sampleArtists.filter { it !== similarTo }.map { it.item() },
                label = "Similar to",
                thumbnail = similarTo.picture,
                isThumbnailRound = true,
            ),
            Shelf("New releases", sampleAlbums.sortedByDescending { it.year }.take(8).map { it.item() }),
            Shelf("Charts", songs.take(12), ShelfStyle.SONGS),
            Shelf("Mixed for you", playlists.filter { it.author == EDITOR }.map { it.item() }),
        )
    }

    private fun String.matches(query: String) = contains(query, ignoreCase = true)

    private fun Item.matches(query: String) =
        title.matches(query) || artist?.matches(query) == true || (kind == ItemKind.SONG && album?.matches(query) == true)

    fun search(query: String): List<Shelf> {
        val text = query.trim()
        if (text.isEmpty()) return emptyList()
        val artists = sampleArtists.filter { it.name.matches(text) }.map { it.item() }
        val albums = sampleAlbums.map { it.item() }.filter { it.matches(text) }
        val matchingSongs = songs.filter { it.matches(text) }.take(20)
        val matchingPlaylists =
            playlists.filter { playlist -> playlist.title.matches(text) || playlist.songs.count { it.artist?.matches(text) == true } >= 3 }.map { it.item() }
        val top = artists.firstOrNull() ?: albums.firstOrNull { it.title.matches(text) } ?: matchingSongs.firstOrNull()
        return listOf(
            "Top result" to listOfNotNull(top),
            "Songs" to matchingSongs,
            "Albums" to albums,
            "Artists" to artists,
            "Playlists" to matchingPlaylists,
        ).filter { it.second.isNotEmpty() }.map { (title, items) -> Shelf(title, items, ShelfStyle.SONGS) }
    }

    fun searchSuggestions(query: String): List<String> {
        val text = query.trim()
        if (text.isEmpty()) return emptyList()
        val names = sampleArtists.map { it.name } + sampleAlbums.map { it.title } + songs.map { it.title }
        return names.map { it.lowercase() }.filter { it.contains(text, ignoreCase = true) }.distinct()
            .sortedBy { !it.startsWith(text, ignoreCase = true) }.take(7)
    }

    fun searchLibrary(query: String): List<Item> {
        val text = query.trim()
        if (text.isEmpty()) return emptyList()
        val everything = libraryItems(LibraryKind.ARTISTS) + libraryItems(LibraryKind.ALBUMS) + libraryItems(LibraryKind.PLAYLISTS) + likedSongs()
        return everything.filter { it.matches(text) }
    }

    fun rememberSearch(item: Item) {
        recentSearches.remove(item)
        recentSearches.add(0, item)
    }

    private val months = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")

    fun album(id: String): Detail {
        val album = albumsById[id] ?: throw NoSuchElementException("No sample album $id")
        val artist = album.artist()
        val others = albumsBy(artist.id).filter { it !== album }.map { it.item() }
        val sameGenre = sampleAlbums.filter { it.genre == album.genre && it.artistId != artist.id }
        val alsoLike = (sameGenre + sampleAlbums.filter { it.artistId != artist.id && it !in sameGenre }).take(6).map { it.item() }
        return Detail(
            title = album.title,
            subtitle = artist.name,
            thumbnail = album.cover,
            tracks = album.tracks.map { it.item(album) },
            shelves = listOfNotNull(
                Shelf("More by ${artist.name}", others).takeIf { others.isNotEmpty() },
                Shelf("You might also like", alsoLike),
            ),
            id = id,
            kind = ItemKind.ALBUM,
            artist = artist.name,
            artistId = artist.id,
            year = album.year,
            genre = album.genre,
            isExplicit = album.explicit,
            // The snapshot keeps the year only; the day is made up but stable.
            releaseDate = "${album.title.length % 27 + 1} ${months[album.id.length % 12]} ${album.year}",
            label = album.label,
        )
    }

    fun artist(id: String): Detail {
        val artist = artistsById[id] ?: throw NoSuchElementException("No sample artist $id")
        val featuredOn = playlists.filter { playlist -> playlist.songs.any { it.artistId == id } }.map { it.item() }
        return Detail(
            title = artist.name,
            subtitle = "${artist.followers} subscribers",
            thumbnail = artist.picture,
            tracks = songsBy(artist.name).take(10),
            shelves = listOfNotNull(
                Shelf("Albums", albumsBy(id).sortedByDescending { it.year }.map { it.item() }),
                Shelf("Featured on", featuredOn).takeIf { featuredOn.isNotEmpty() },
                Shelf("Fans might also like", sampleArtists.filter { it !== artist }.map { it.item() }),
            ),
            id = id,
            kind = ItemKind.ARTIST,
            artist = artist.name,
            artistId = id,
            about = artist.about,
        )
    }

    fun playlist(id: String): Detail {
        if (id == LIKED_SONGS_ID) {
            return Detail("Liked songs", OWNER, null, likedSongs(), emptyList(), id, ItemKind.PLAYLIST, artist = OWNER)
        }
        val playlist = playlists.firstOrNull { it.id == id } ?: throw NoSuchElementException("No sample playlist $id")
        val featured = playlist.songs.mapNotNull { artistsById[it.artistId] }.distinct().map { it.item() }
        return Detail(
            title = playlist.title,
            subtitle = playlist.author,
            thumbnail = playlist.songs.firstOrNull()?.thumbnail,
            tracks = playlist.songs.toList(),
            shelves = listOfNotNull(Shelf("Featured artists", featured).takeIf { featured.isNotEmpty() }),
            id = id,
            kind = ItemKind.PLAYLIST,
            artist = playlist.author,
            about = playlist.description.ifEmpty { null },
        )
    }

    private val moods = listOf("Chill" to "pl-sunday", "Party" to "pl-french", "Workout" to "pl-gym", "Focus" to "pl-rain", "Commute" to "pl-night")
    private val palette = listOf<Long>(0xE8384F, 0x7A5AF8, 0x1F9D8B, 0xF2762E, 0x2D7FF9, 0xC2409F, 0x5E8C31, 0xD9A400, 0x3B4BA8, 0xB5483A, 0x0E8FA3, 0x8A5A44)

    fun categories(): List<BrowseCategory> {
        val moodRows = moods.map { (title, _) -> Triple("mood:$title", title, "Moods & moments") }
        val genres = sampleAlbums.map { it.genre }.distinct().map { Triple("genre:$it", it, "Genres") }
        return (moodRows + genres).mapIndexed { index, (id, title, section) ->
            BrowseCategory(id, title, palette[index % palette.size], section)
        }
    }

    fun category(id: String): List<Shelf> {
        val name = id.substringAfter(':')
        if (id.startsWith("mood:")) {
            val playlist = playlists.first { it.id == moods.first { mood -> mood.first == name }.second }
            return listOf(
                Shelf("Playlists", (listOf(playlist) + playlists.filter { it !== playlist }.take(4)).map { it.item() }),
                Shelf("Songs", playlist.songs.toList(), ShelfStyle.SONGS),
            )
        }
        val albums = sampleAlbums.filter { it.genre == name }
        val albumIds = albums.map { it.id }
        return listOf(
            Shelf("Albums", albums.map { it.item() }),
            Shelf("Popular songs", songs.filter { it.albumId in albumIds }.take(12), ShelfStyle.SONGS),
            Shelf("Artists", albums.map { it.artist() }.distinct().map { it.item() }),
        )
    }

    fun libraryOverview(): LibraryOverview =
        LibraryOverview(
            pinned = listOf(likedPlaylist(), playlists[5].item(), sampleArtists[0].item(), libraryAlbums[2].item(), sampleArtists[3].item(), playlists[1].item()),
            recentlyAdded = playlists.filter { it.author == OWNER }.reversed().map { it.item() }.zip(libraryAlbums.reversed().map { it.item() })
                .flatMap { (playlist, album) -> listOf(album, playlist) } + libraryAlbums.reversed().drop(3).map { it.item() },
        )

    fun libraryItems(kind: LibraryKind): List<Item> =
        when (kind) {
            LibraryKind.PLAYLISTS ->
                listOf(likedPlaylist()) + playlists.filter { it.author == OWNER }.reversed().map { it.item() } + playlists.filter { it.author == EDITOR }.take(3).map { it.item() }
            LibraryKind.ARTISTS -> libraryAlbums.map { it.artist() }.distinct().sortedBy { it.name }.map { it.item() }
            LibraryKind.ALBUMS -> libraryAlbums.sortedBy { it.title }.map { it.item() }
            LibraryKind.SONGS -> likedSongs()
            LibraryKind.DOWNLOADED -> libraryAlbums.take(3).flatMap { album -> album.tracks.map { it.item(album) } }
            LibraryKind.HISTORY -> history
        }

    fun createPlaylist(name: String): Item {
        val playlist = SamplePlaylist("pl-user-${playlists.size}", name.trim().ifEmpty { "New playlist" }, OWNER, "", mutableListOf())
        playlists += playlist
        version.value++
        return playlist.item()
    }

    fun addablePlaylists(): List<Item> = playlists.filter { it.author == OWNER }.reversed().map { it.item() }

    fun duplicateCounts(songIds: List<String>): Map<String, Int> =
        playlists.filter { it.author == OWNER }.associate { playlist -> playlist.id to playlist.songs.map { it.id }.distinct().count { it in songIds } }

    fun addToPlaylist(playlistId: String, added: List<Item>, skipDuplicates: Boolean) {
        val songsToAdd = added.filter { it.kind == ItemKind.SONG }
        if (playlistId == LIKED_SONGS_ID) {
            IosPlayer.setFavourites(IosPlayer.state.value.favouriteIds + songsToAdd.map { it.id })
        } else {
            val songs = playlists.firstOrNull { it.id == playlistId }?.songs ?: return
            songs.addAll(if (skipDuplicates) songsToAdd.filterNot { song -> songs.any { it.id == song.id } } else songsToAdd)
            version.value++
        }
    }

    /** The most played songs, artists and albums, the same whatever the period. */
    fun stats(): Triple<List<Item>, List<Item>, List<Item>> =
        Triple(songs.take(20), sampleArtists.map { it.item() }, sampleAlbums.take(8).map { it.item() })

    /** What plays on after [queued] ends: other popular songs, the same every time. */
    fun autoplayAfter(queued: List<Item>): List<Item> {
        val queuedIds = queued.map { it.id }.toSet()
        return songs.filter { it.id !in queuedIds }.shuffled(Random(queuedIds.size)).take(10)
    }

    // Placeholder lines written for this app, not the lyrics of any song.
    private val lyricLines =
        listOf(
            "This is where the first line goes",
            "Sample words to fill the space",
            "Every screen deserves a song",
            "Even one that isn't real",
            "",
            "Scroll along, the timing's true",
            "Lines light up as seconds pass",
            "Tap a line to jump ahead",
            "The music follows where you go",
            "",
            "Nothing here was ever sung",
            "Just a stand-in for the show",
            "When the real words come along",
            "These ones quietly let go",
            "",
            "One more round before we fade",
            "Placeholder, start to end",
            "Thank you for reading along",
        )

    fun lyrics(trackId: String): List<LyricLine> {
        val duration = songs.firstOrNull { it.id == trackId }?.durationSeconds ?: 180
        val lines = mutableListOf<LyricLine>()
        var time = 8.0
        var next = 0
        while (time < duration - 12) {
            val text = lyricLines[next % lyricLines.size]
            // An empty line is an instrumental break.
            val index = next % lyricLines.size
            if (text.isEmpty()) {
                time += 6.0
            } else {
                // The second verse is a duet, and two lines have background vocals, to try the Accompanist view on.
                val background = if (index == 2 || index == 6) listOf(sampleLine(time + 2.2, "(oh, oh)", isEnd = index == 6, sing = 1.8)) else emptyList()
                lines += sampleLine(time, text, isEnd = index in 5..8 && index % 2 == 0, sing = 3.6).copy(background = background)
            }
            time += 4.2
            next++
        }
        return lines
    }

    /** A line sung evenly word by word over [sing] seconds. */
    private fun sampleLine(start: Double, text: String, isEnd: Boolean, sing: Double): LyricLine {
        val parts = text.split(" ")
        val step = sing / parts.size
        val words = parts.mapIndexed { i, part -> LyricWord(if (i < parts.lastIndex) "$part " else part, start + i * step, start + (i + 1) * step) }
        return LyricLine(start, text, words, start + sing, isEnd)
    }
}
