package com.metrolist.music.ios

import com.metrolist.innertube.YouTube
import com.metrolist.innertube.utils.YouTubeUrlParser

// Links pasted into search, opened as metrolist:// URLs or shared to the app, in the order Android's deep link handler checks them.

enum class LinkKind { SONG, ALBUM, PLAYLIST, ARTIST, ROOM }

/** [id] is a video id, an album browse id or OLAK5uy_ list id (see [albumBrowseId]), a playlist id, a channel id or a room code. */
data class LinkTarget(val kind: LinkKind, val id: String)

// Android's invitation is https://metrolist.cc/listen?code=X; metrolist://listen?code=X and metrolist://listen/X say the same.
private val roomLink = Regex("""(?:metrolist://|metrolist\.cc/)listen(?:/|\?(?:[^#\s]*&)?(?:code|room)=)([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)
private const val YOUTUBE = """(?:https?://)?(?:www\.|m\.|music\.)?youtube\.com/"""
private val playlistLink = Regex("""${YOUTUBE}playlist\?(?:[^#\s]*&)?list=([A-Za-z0-9_-]+)""")
private val browseLink = Regex("""${YOUTUBE}browse/([A-Za-z0-9_-]+)""")
private val channelLink = Regex("""${YOUTUBE}channel/([A-Za-z0-9_-]+)""")

/** The first link found in [text]; null when it holds none Metrolist can open. */
fun parseLink(text: String): LinkTarget? {
    roomLink.find(text)?.let { return LinkTarget(LinkKind.ROOM, it.groupValues[1].uppercase()) }
    playlistLink.find(text)?.let {
        val id = it.groupValues[1]
        return LinkTarget(if (id.startsWith(ALBUM_LIST_PREFIX)) LinkKind.ALBUM else LinkKind.PLAYLIST, id)
    }
    browseLink.find(text)?.let {
        val id = it.groupValues[1]
        return when {
            id.startsWith("VL") -> LinkTarget(LinkKind.PLAYLIST, id.removePrefix("VL"))
            id.startsWith("UC") -> LinkTarget(LinkKind.ARTIST, id)
            else -> LinkTarget(LinkKind.ALBUM, id)
        }
    }
    channelLink.find(text)?.let { return LinkTarget(LinkKind.ARTIST, it.groupValues[1]) }
    return (YouTubeUrlParser.parse(text) as? YouTubeUrlParser.ParsedUrl.Video)?.let { LinkTarget(LinkKind.SONG, it.id) }
}

/** The song a video link points to; null when YouTube does not know it. */
@Throws(Throwable::class)
suspend fun linkedSong(videoId: String): Item? = YouTube.queue(listOf(videoId)).getOrThrow().firstOrNull()?.toItem()

/** An album's browse id; an album's playlist link (OLAK5uy_) is looked up, as on Android. */
@Throws(Throwable::class)
suspend fun albumBrowseId(id: String): String? =
    if (id.startsWith(ALBUM_LIST_PREFIX)) YouTube.albumSongs(id).getOrThrow().firstOrNull()?.album?.id else id

private const val ALBUM_LIST_PREFIX = "OLAK5uy_"
