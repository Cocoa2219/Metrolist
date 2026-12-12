package com.metrolist.music.playback

fun downloadArtworkUrls(
    songArtwork: String?,
    albumArtwork: String?,
): List<String> = listOfNotNull(songArtwork, albumArtwork).filter(String::isNotBlank).distinct()

fun downloadContentLength(
    statusCode: Int,
    contentRange: String?,
    contentLength: String?,
): Long? {
    val rangePattern =
        when (statusCode) {
            206 -> PARTIAL_CONTENT_RANGE
            416 -> UNSATISFIED_CONTENT_RANGE
            else -> null
        }
    if (rangePattern != null) {
        return contentRange
            ?.trim()
            ?.let(rangePattern::matchEntire)
            ?.groupValues
            ?.get(1)
            ?.toLongOrNull()
            ?.takeIf { it > 0L }
    }
    return if (statusCode == 200) contentLength?.toLongOrNull()?.takeIf { it > 0L } else null
}

private val PARTIAL_CONTENT_RANGE = Regex("""bytes\s+0-0/(\d+)""", RegexOption.IGNORE_CASE)
private val UNSATISFIED_CONTENT_RANGE = Regex("""bytes\s+\*/(\d+)""", RegexOption.IGNORE_CASE)

/**
 * The next byte range to ask for when a stream is fetched in sequential ranged requests, or null
 * once [offset] has reached [totalLength]. An unknown [totalLength] always gives a full chunk; the
 * caller then stops at the first response shorter than it asked for.
 */
fun nextDownloadRange(
    offset: Long,
    chunkSize: Long,
    totalLength: Long?,
): LongRange? {
    require(offset >= 0L && chunkSize > 0L)
    if (totalLength != null && offset >= totalLength) return null
    val end = offset + chunkSize
    return offset..(if (totalLength != null) minOf(end, totalLength) else end) - 1
}
