package com.metrolist.music.extensions

import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.utils.ArtistNameAliases

fun MediaMetadata.withResolvedArtistNameAliases(): MediaMetadata {
    val resolvedArtists =
        artists.map { artist ->
            artist.copy(name = ArtistNameAliases.resolve(artist.id, artist.name))
        }
    return if (resolvedArtists == artists) this else copy(artists = resolvedArtists)
}
