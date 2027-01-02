/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.extensions

import android.os.Bundle
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata.MEDIA_TYPE_MUSIC
import androidx.media3.session.MediaConstants.EXTRAS_KEY_IS_EXPLICIT
import androidx.media3.session.MediaConstants.EXTRAS_VALUE_ATTRIBUTE_PRESENT
import com.metrolist.music.models.youTubeId
import com.metrolist.music.models.songStartOf
import com.metrolist.innertube.models.SongItem
import com.metrolist.music.db.entities.Song
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.toMediaMetadata

val MediaItem.metadata: MediaMetadata?
    get() = localConfiguration?.tag as? MediaMetadata

/** The id of the stream that plays: the video's for a song inside one. */
val MediaItem.streamId: String get() = youTubeId(mediaId)

fun Song.toMediaItem() = toMediaMetadata().toMediaItem()

fun SongItem.toMediaItem() = toMediaMetadata().toMediaItem()

fun MediaMetadata.toMediaItem(): MediaItem {
    val resolvedMetadata = withResolvedArtistNameAliases()
    val artistNames = resolvedMetadata.artists.joinToString { it.name }
    return MediaItem.Builder()
        .setMediaId(resolvedMetadata.id)
        .setUri(youTubeId(resolvedMetadata.id))
        .setCustomCacheKey(youTubeId(resolvedMetadata.id))
        .apply {
            val startMs = (songStartOf(resolvedMetadata.id) ?: return@apply) * 1000L
            setClippingConfiguration(
                MediaItem.ClippingConfiguration
                    .Builder()
                    .setStartPositionMs(startMs)
                    .setEndPositionMs(startMs + resolvedMetadata.duration.coerceAtLeast(1) * 1000L)
                    .build(),
            )
        }
        .setTag(resolvedMetadata)
        .setMediaMetadata(
            androidx.media3.common.MediaMetadata.Builder()
                .setTitle(resolvedMetadata.title)
                .setSubtitle(artistNames)
                .setArtist(artistNames)
                .setArtworkUri(resolvedMetadata.thumbnailUrl?.toUri())
                .setAlbumTitle(resolvedMetadata.album?.title)
                .setAlbumArtist(resolvedMetadata.artists.firstOrNull()?.name)
                .setDisplayTitle(resolvedMetadata.title)
                .setMediaType(MEDIA_TYPE_MUSIC)
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setExtras(Bundle().apply {
                    resolvedMetadata.thumbnailUrl?.let { putString("artwork_uri", it) }
                    if (resolvedMetadata.explicit) putLong(EXTRAS_KEY_IS_EXPLICIT, EXTRAS_VALUE_ATTRIBUTE_PRESENT)
                })
                .build(),
        ).build()
}

fun MediaItem.withUpdatedMetadata(updatedMetadata: MediaMetadata): MediaItem {
    val resolvedMetadata = updatedMetadata.withResolvedArtistNameAliases()
    val artistNames = resolvedMetadata.artists.joinToString { it.name }
    return buildUpon()
        .setTag(resolvedMetadata)
        .setMediaMetadata(
            mediaMetadata.buildUpon()
                .setTitle(resolvedMetadata.title)
                .setDisplayTitle(resolvedMetadata.title)
                .setSubtitle(artistNames)
                .setArtist(artistNames)
                .setArtworkUri(resolvedMetadata.thumbnailUrl?.toUri())
                .setAlbumTitle(resolvedMetadata.album?.title)
                .setAlbumArtist(resolvedMetadata.artists.firstOrNull()?.name)
                .setExtras(Bundle().apply {
                    resolvedMetadata.thumbnailUrl?.let { putString("artwork_uri", it) }
                    if (resolvedMetadata.explicit) putLong(EXTRAS_KEY_IS_EXPLICIT, EXTRAS_VALUE_ATTRIBUTE_PRESENT)
                })
                .build(),
        ).build()
}
