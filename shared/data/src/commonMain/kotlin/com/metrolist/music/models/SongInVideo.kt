package com.metrolist.music.models

// A song inside a long video has an id of its own: the video's, a mark no YouTube id has, and the second it starts
// at. Its length is the song's, and its album stands for the video. YouTube knows only the video.

private const val MARK = '#'

fun songInVideoId(videoId: String, startSeconds: Int): String = "$videoId$MARK$startSeconds"

fun isSongInVideo(id: String): Boolean = MARK in id

/** The second of its video the song starts at; null for a track of its own. */
fun songStartOf(id: String): Int? = if (isSongInVideo(id)) id.substringAfterLast(MARK).toIntOrNull() else null

/** The id YouTube knows: the video's for a song inside one, else [id]. */
fun youTubeId(id: String): String = id.substringBefore(MARK)
