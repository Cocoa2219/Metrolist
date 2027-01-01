package com.metrolist.music.ios

import com.metrolist.music.db.entities.Album
import com.metrolist.music.db.entities.Artist
import com.metrolist.music.db.entities.ArtistEntity
import com.metrolist.music.db.entities.LocalItem
import com.metrolist.music.db.entities.Playlist
import com.metrolist.music.db.entities.Song
import com.metrolist.music.models.isSongInVideo
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.models.youTubeId

// Library rows as the flat items of the SwiftUI screens.

/**
 * A video's 16:9 frame when its stored artwork is a square crop; mqdefault always exists and
 * [videoArtworkUrls] upgrades it to a sharper frame when there is one.
 */
internal fun videoFrameUrl(id: String, thumbnail: String?): String =
    thumbnail?.takeIf { "ytimg.com/vi" in it } ?: "https://i.ytimg.com/vi/$id/mqdefault.jpg"

internal fun Song.toItem(): Item {
    // A video row can be stored with a square crop of its frame; it gets the frame itself.
    val framed = song.isVideo && !song.isEpisode && !song.isLocal && !song.isUploaded && song.uploadEntityId == null
    val thumbnail = if (framed) videoFrameUrl(youTubeId(id), thumbnailUrl) else thumbnailUrl
    val metadata = toMediaMetadata().let { if (framed) it.copy(thumbnailUrl = thumbnail) else it }
    val artist = metadata.artists.firstOrNull()
    return Item(
        id, ItemKind.SONG, title, metadata.artists.joinToString { it.name }.ifEmpty { if (isSongInVideo(id)) metadata.album?.title else null }, thumbnail, song.explicit,
        // The database stores -1 for an unknown duration.
        durationSeconds = song.duration.coerceAtLeast(0),
        artist = artist?.name,
        artistId = ArtistEntity.pageId(artist?.id),
        album = metadata.album?.title,
        // A song inside a video has the video for its album, which has no page.
        albumId = metadata.album?.id.takeUnless { isSongInVideo(id) },
        year = song.year,
        metadata = metadata,
        isVideo = song.isVideo,
        artists = metadata.artists.mapNotNull { artist -> ArtistEntity.pageId(artist.id)?.let { ArtistRef(it, artist.name) } },
    )
}

internal fun Album.toItem(): Item =
    Item(
        id, ItemKind.ALBUM, title,
        listOfNotNull(artists.joinToString { it.name }.ifEmpty { null }, album.year?.toString()).joinToString(" • ").ifEmpty { null },
        thumbnailUrl, album.explicit,
        artist = artists.firstOrNull()?.name,
        artistId = ArtistEntity.pageId(artists.firstOrNull()?.id),
        year = album.year,
        artists = artists.mapNotNull { artist -> ArtistEntity.pageId(artist.id)?.let { ArtistRef(it, artist.name) } },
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
