/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

private val YTIMG_VIDEO_THUMBNAIL_PATTERN =
    Regex("^(https://i\\.ytimg\\.com/vi/[^/]+/)(default|mqdefault|hqdefault|sddefault)\\.jpg(\\?.*)?$")

/** Sharper variants of a YouTube video thumbnail, best first; none of them is published for every video. */
fun higherResThumbnailCandidates(url: String): List<String> {
    val match = YTIMG_VIDEO_THUMBNAIL_PATTERN.matchEntire(url) ?: return emptyList()
    val base = match.groupValues[1]
    return if (match.groupValues[2] == "sddefault") {
        listOf("${base}maxresdefault.jpg")
    } else {
        listOf("${base}maxresdefault.jpg", "${base}sddefault.jpg")
    }
}
