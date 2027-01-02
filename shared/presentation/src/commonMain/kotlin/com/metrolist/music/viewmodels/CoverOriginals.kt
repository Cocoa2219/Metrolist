package com.metrolist.music.viewmodels

import com.metrolist.innertube.models.SongItem

// Which song a cover's title names.
// ponytail: goes by titles alone, so a cover that does not call itself one reads as an original.

private const val STYLES = "(?:\\b(?:acoustic|piano|guitar|violin|drum|vocal|rock|metal|live|band|male|female|full|dance)\\s+)*"
private const val AFTER_COVER = "(?:\\s+(?:version|ver\\.?|song|video|live|hd))*\\s*(?=$|[-–—|/:,.()\\[\\]【】])"

/** "cover by X", "cover" closing a part of the title or opening a bracket, or a Korean, Japanese or Chinese word for it; not "Cover Me Up". */
private val COVER_MARK =
    Regex("$STYLES\\b(?:cover(?:ed)?\\s+by\\b[^)\\]】|]*|cover$AFTER_COVER)|(?<=[(\\[【])cover\\b|커버|カバー|歌ってみた|翻唱", RegexOption.IGNORE_CASE)
private val BRACKETED = Regex("[(\\[【]([^)\\]】]*)[)\\]】]")
private val SEPARATOR = Regex("\\s-\\s|[–—|/:,~「」『』]")
private val LATIN = Regex("[a-z]")

fun isCover(title: String): Boolean = COVER_MARK.containsMatchIn(title)

/** Lowercase words with single spaces between them, and none of the punctuation. */
private fun words(text: String): String =
    text.lowercase()
        .filterNot { it == '\'' || it == '’' }
        .map { if (it.isLetterOrDigit()) it else ' ' }
        .joinToString("")
        .split(' ')
        .filter { it.isNotEmpty() }
        .joinToString(" ")

private fun String.hasWords(part: String): Boolean = part.isNotEmpty() && " $this ".contains(" $part ")

/** A name without what it has in brackets, and the bracketed part too when it is the name in another script: "밤편지 (Through the Night)". */
private fun names(name: String): List<String> {
    val outer = words(name.replace(BRACKETED, " "))
    val inner = BRACKETED.findAll(name).map { words(it.groupValues[1]) }.filter { it.isNotEmpty() }
    return (listOf(outer) + inner.filter { LATIN.containsMatchIn(it) != LATIN.containsMatchIn(outer) }).filter { it.isNotEmpty() }
}

/** A cover's title without the words about the cover; of the brackets only "(Coldplay cover)" is kept, as "Coldplay". */
private fun withoutCoverMarks(title: String): String =
    title
        .replace(BRACKETED) { match -> if (isCover(match.value)) " - ${match.groupValues[1].replace(COVER_MARK, " ")} " else " " }
        .replace(COVER_MARK, " ")

/** What to search for to find the original of the cover [title] by [coverArtists]. */
fun originalSongQuery(title: String, coverArtists: List<String>): String {
    val query = coverArtists.map(::words).filter { it.isNotEmpty() }.fold(" ${words(withoutCoverMarks(title))} ") { text, artist ->
        text.replace(" $artist ", " ")
    }
    return query.trim().ifEmpty { words(title) }
}

/**
 * The original among the [results] for [originalSongQuery]: one whose title and artist the cover names, else a
 * song (a video may be a cover itself) whose title is a whole part of the cover's: "Hello (cover by X)". Null
 * rather than a loose match.
 */
fun pickOriginal(title: String, coverArtists: List<String>, results: List<SongItem>): SongItem? {
    val text = words(title)
    val parts = withoutCoverMarks(title).split(SEPARATOR).map(::words)
    val own = coverArtists.map(::words)
    val songs =
        results
            .filter { song -> !isCover(song.title) && song.artists.none { words(it.name) in own } }
            // "Ditto" before "Ditto (250 remix)".
            .sortedBy { BRACKETED.containsMatchIn(it.title) }
    return songs.firstOrNull { song ->
        names(song.title).any(text::hasWords) && song.artists.any { artist -> names(artist.name).any(text::hasWords) }
    } ?: songs.firstOrNull { song -> !song.isVideoSong && names(song.title).any { it in parts } }
}
