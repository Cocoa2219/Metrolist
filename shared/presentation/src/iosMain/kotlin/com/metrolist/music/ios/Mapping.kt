package com.metrolist.music.ios

import com.metrolist.music.db.entities.Album
import com.metrolist.music.db.entities.Artist
import com.metrolist.music.db.entities.LocalItem
import com.metrolist.music.db.entities.Playlist
import com.metrolist.music.db.entities.Song
import com.metrolist.music.models.toMediaMetadata

// Library rows as the flat items of the SwiftUI screens.

internal fun Song.toItem(): Item {
    val metadata = toMediaMetadata()
    val artist = metadata.artists.firstOrNull()
    return Item(
        id, ItemKind.SONG, title, metadata.artists.joinToString { it.name }.ifEmpty { null }, thumbnailUrl, song.explicit,
        // The database stores -1 for an unknown duration.
        durationSeconds = song.duration.coerceAtLeast(0),
        artist = artist?.name,
        artistId = artist?.id,
        album = metadata.album?.title,
        albumId = metadata.album?.id,
        year = song.year,
        metadata = metadata,
        isVideo = song.isVideo,
        artists = metadata.artists.mapNotNull { artist -> artist.id?.let { ArtistRef(it, artist.name) } },
    )
}

internal fun Album.toItem(): Item =
    Item(
        id, ItemKind.ALBUM, title,
        listOfNotNull(artists.joinToString { it.name }.ifEmpty { null }, album.year?.toString()).joinToString(" • ").ifEmpty { null },
        thumbnailUrl, album.explicit,
        artist = artists.firstOrNull()?.name,
        artistId = artists.firstOrNull()?.id,
        year = album.year,
        artists = artists.map { ArtistRef(it.id, it.name) },
    )

internal fun Artist.toItem(): Item = Item(id, ItemKind.ARTIST, title, null, thumbnailUrl, false)

internal fun Playlist.toItem(): Item =
    Item(id, ItemKind.PLAYLIST, title, null, thumbnails.firstOrNull(), false, isEditable = playlist.isEditable, browseId = playlist.browseId)

internal fun LocalItem.toItem(): Item =
    when (this) {
        is Song -> toItem()
        is Album -> toItem()
        is Artist -> toItem()
        is Playlist -> toItem()
    }
