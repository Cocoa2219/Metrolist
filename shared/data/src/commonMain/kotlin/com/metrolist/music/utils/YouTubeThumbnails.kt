/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

private val YTIMG_VIDEO_THUMBNAIL_PATTERN =
    Regex("^(https://i\\.ytimg\\.com/vi/[^/]+/)(default|mqdefault|hqdefault|sddefault|hq720)\\.jpg(\\?.*)?$")

/**
 * Sharper variants of a YouTube video thumbnail, best first; none of them is published for every video.
 * Both are 16:9 (1280×720); sddefault is left out because it is 4:3 with black bars.
 */
fun higherResThumbnailCandidates(url: String): List<String> {
    val match = YTIMG_VIDEO_THUMBNAIL_PATTERN.matchEntire(url) ?: return emptyList()
    val base = match.groupValues[1]
    return if (match.groupValues[2] == "hq720") {
        listOf("${base}maxresdefault.jpg")
    } else {
        listOf("${base}maxresdefault.jpg", "${base}hq720.jpg")
    }
}
