package com.metrolist.music.playback

class CachedSongFile(
    val name: String,
    val bytes: Long,
    /** Any clock, as long as a later use is a larger number. */
    val lastUsed: Double,
)

/** The files to delete so that the song cache fits in [maxBytes]: the ones used longest ago go first. */
fun songCacheEvictions(files: List<CachedSongFile>, maxBytes: Long): List<String> {
    var total = files.sumOf { it.bytes }
    return files
        .sortedBy { it.lastUsed }
        .takeWhile { file -> (total > maxBytes).also { over -> if (over) total -= file.bytes } }
        .map { it.name }
}
