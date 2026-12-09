// Modified by Metrolist: scenes carry their source lyrics so a previous scene can stay on screen.
package com.mocharealm.accompanist.lyrics.ui.internal.scene

import com.mocharealm.accompanist.lyrics.core.model.SyncedLyrics
import com.mocharealm.accompanist.lyrics.ui.internal.playback.LyricsPlaybackTimeline
import com.mocharealm.accompanist.lyrics.ui.preparation.PreparedLyrics
import com.mocharealm.accompanist.lyrics.ui.internal.rendering.LyricsRenderResources

/** A scene owns prepared geometry, an on-demand raster cache and view-local playback. */
internal class LyricsScene(
    val source: SyncedLyrics,
    val lyrics: PreparedLyrics,
    val timeline: LyricsPlaybackTimeline,
    val resources: LyricsRenderResources,
    val items: LyricsItemMapping,
)
