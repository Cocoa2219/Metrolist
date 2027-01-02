package com.metrolist.paxsenix

import kotlinx.atomicfu.locks.synchronized
import kotlinx.atomicfu.locks.SynchronizedObject
import com.metrolist.music.core.padZero
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.lyrics.TtmlLyrics
import com.metrolist.music.lyrics.isTtml
import com.metrolist.music.lyrics.lyricsQuality
import com.metrolist.paxsenix.models.AppleMusicSearchResponse
import com.metrolist.paxsenix.models.LyricsResponse

import com.metrolist.paxsenix.models.SearchResult
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.ClientRequestException
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import co.touchlab.kermit.Logger
import io.ktor.http.encodeURLParameter
import kotlin.math.abs

/**
 * Which search results may count as the song. [rejectsTitle] drops results by title, e.g. other
 * versions of it.
 */
data class ResultFilter(
    val requireDuration: Boolean = true,
    val toleranceSeconds: Int = 10,
    val exactTitle: Boolean = false,
    val matchArtist: Boolean = false,
    val rejectsTitle: (String) -> Boolean = { false },
)

object Paxsenix {
    @kotlin.concurrent.Volatile
    private var client: HttpClient? = null
    private var appVersion: String = "Unknown"
    private val lock = SynchronizedObject()

    fun init(context: PlatformContext) {
        if (client != null) return // Already initialized
        
        synchronized(lock) {
            if (client != null) return
            
            appVersion = appVersionName(context)

            Logger.d("Initializing Paxsenix with version: $appVersion")
            
            client = HttpClient {
                install(HttpTimeout) {
                    requestTimeoutMillis = 15000
                    connectTimeoutMillis = 10000
                }
                install(ContentNegotiation) {
                    json(
                        Json {
                            isLenient = true
                            ignoreUnknownKeys = true
                        },
                    )
                }

                defaultRequest {
                    url("https://lyrics.paxsenix.org")
                    header("User-Agent", "Metrolist/$appVersion")
                }

                expectSuccess = true
            }
            
            Logger.d("Paxsenix HTTP client initialized")
        }
    }

    private val httpClient: HttpClient
        get() = client ?: throw IllegalStateException("Paxsenix.init() must be called before using Paxsenix")

    private const val APPLE_MUSIC_API_BASE = "https://amp-api.music.apple.com/v1/catalog/us"

    private val appleJson = Json { ignoreUnknownKeys = true }
    @kotlin.concurrent.Volatile
    private var appleTokenManager: AppleTokenManager? = null
    private val tokenManager: AppleTokenManager
        get() = appleTokenManager ?: synchronized(lock) {
            appleTokenManager ?: AppleTokenManager(httpClient).also { appleTokenManager = it }
        }

    private val titleCleanupPatterns = listOf(
        Regex("""\s*\(.*?(official|video|audio|lyrics|lyric|visualizer|hd|hq|4k|remaster|remix|live|acoustic|version|edit|extended|radio|clean|explicit).*?\)""", RegexOption.IGNORE_CASE),
        Regex("""\s*\[.*?(official|video|audio|lyrics|lyric|visualizer|hd|hq|4k|remaster|remix|live|acoustic|version|edit|extended|radio|clean|explicit).*?\]""", RegexOption.IGNORE_CASE),
        Regex("""\s*【.*?】"""),
        Regex("""\s*\|.*$"""),
        Regex("""\s*-\s*(official|video|audio|lyrics|lyric|visualizer).*$""", RegexOption.IGNORE_CASE),
        Regex("""\s*\(feat\..*?\)""", RegexOption.IGNORE_CASE),
        Regex("""\s*\(ft\..*?\)""", RegexOption.IGNORE_CASE),
        Regex("""\s*feat\..*$""", RegexOption.IGNORE_CASE),
        Regex("""\s*ft\..*$""", RegexOption.IGNORE_CASE),
        Regex("""\s*\([^)]*\d{4}[^)]*\)""", RegexOption.IGNORE_CASE),
    )

    private val artistSeparators = listOf(" & ", " and ", ", ", " x ", " X ", " feat. ", " feat ", " ft. ", " ft ", " featuring ", " with ")

    private fun cleanTitle(title: String): String {
        var cleaned = title.trim()
        for (pattern in titleCleanupPatterns) {
            cleaned = cleaned.replace(pattern, "")
        }
        return cleaned.trim()
    }

    private fun cleanArtist(artist: String): String {
        var cleaned = artist.trim()
        for (separator in artistSeparators) {
            if (cleaned.contains(separator, ignoreCase = true)) {
                cleaned = cleaned.split(separator, ignoreCase = true, limit = 2)[0]
                break
            }
        }
        return cleaned.trim()
    }

    private suspend fun search(query: String): List<SearchResult> = runCatching {
        Logger.d("Searching Apple Music for: $query")
        
        val token = tokenManager.getToken()
        return@runCatching searchWithToken(token, query)
    }.getOrElse { e ->
        if (e is ClientRequestException && e.response.status.value == 401) {
            tokenManager.clearToken()
            return@getOrElse runCatching {
                val newToken = tokenManager.getToken()
                searchWithToken(newToken, query)
            }.getOrElse { e2 ->
                Logger.e("Search retry error: ${e2.message}", e2)
                emptyList()
            }
        }
        Logger.e("Search error: ${e.message}", e)
        emptyList()
    }
    
    private suspend fun searchWithToken(token: String, query: String): List<SearchResult> {
        val encodedQuery = query.encodeURLParameter(spaceToPlus = true)
        
        val response = httpClient.get("$APPLE_MUSIC_API_BASE/search?term=$encodedQuery&types=songs&limit=25&l=en-US&platform=web&format[resources]=map&include[songs]=artists&extend=artistUrl") {
            header("Authorization", "Bearer $token")
            header("Origin", "https://music.apple.com")
            header("Referer", "https://music.apple.com/")
            header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:95.0) Gecko/20100101 Firefox/95.0")
            header("Accept", "application/json")
            header("Accept-Language", "en-US,en;q=0.5")
            header("x-apple-renewal", "true")
        }
        
        val body = try {
            appleJson.decodeFromString<AppleMusicSearchResponse>(response.bodyAsText())
        } catch (e: Exception) {
            Logger.e("Failed to parse Apple Music search response", e)
            return emptyList()
        }
        
        val songs = body.results.songs?.data ?: return emptyList()
        
        return songs.mapNotNull { songData ->
            val detail = body.resources?.songs?.get(songData.id) ?: return@mapNotNull null
            val attr = detail.attributes
            SearchResult(
                id = songData.id,
                trackName = attr.name,
                artistName = attr.artistName,
                albumName = attr.albumName,
                duration = attr.durationInMillis?.toInt()?.div(1000),
                artwork = attr.artwork?.url?.replace("{w}", "100")?.replace("{h}", "100")?.replace("{f}", "png")
            )
        }.also { results ->
            Logger.d("Apple Music search results count: ${results.size}")
            results.forEach { result ->
                Logger.v("  - ${result.displayName} by ${result.displayArtist} (ID: ${result.id}, Duration: ${result.duration})")
            }
        }
    }

    suspend fun getLyrics(
        title: String,
        artist: String,
        duration: Int,
        album: String? = null,
        filter: ResultFilter = ResultFilter(),
    ): Result<String> = runCatching {
        val cleanedTitle = cleanTitle(title)
        val cleanedArtist = cleanArtist(artist)
        
        Logger.d("getLyrics called: title='$title', artist='$artist', duration=$duration, album=$album")
        Logger.d("Cleaned: title='$cleanedTitle', artist='$cleanedArtist'")
        
        // Try multiple search queries for better matching
        val searchQueries = buildList {
            add("$cleanedTitle $cleanedArtist")
            add(cleanedTitle) // Just title as fallback
            if (!album.isNullOrBlank()) {
                add("$cleanedTitle $cleanedArtist $album")
            }
        }
        
        var allResults: List<Pair<SearchResult, Double>> = emptyList()
        
        for (query in searchQueries) {
            if (allResults.isEmpty()) {
                Logger.d("Trying search query: $query")
                val searchResults = search(query)
                
                if (searchResults.isNotEmpty()) {
                    allResults = scoreAndFilterResults(searchResults, title, artist, duration, filter)
                }
            }
        }
        
        if (allResults.isEmpty()) {
            Logger.w("No tracks found for any query")
            throw IllegalStateException("No tracks found on Paxsenix")
        }

        var bestLyrics: String? = null
        var bestQuality = 0

        for ((result, score) in allResults.take(10)) {
            Logger.d("Trying: ${result.displayName} (ID: ${result.id}, dur: ${result.duration}, score: $score)")
            val lrc = fetchLyricsForTrack(result.id).getOrNull() ?: continue
            if (lrc.isEmpty()) continue
            
            val quality = getQuality(lrc)
            Logger.d("Got lyrics, quality=$quality")
            
            if (quality > bestQuality) {
                bestQuality = quality
                bestLyrics = lrc
            }
            
            if (bestQuality == 3) break // Word-synced is best we can get
        }

        bestLyrics?.let {
            Logger.d("Using Paxsenix lyrics with quality $bestQuality (respects provider order)")
            return Result.success(it)
        }
        
        Logger.w("No lyrics content from Paxsenix for matched tracks")
        return Result.failure(IllegalStateException("No lyrics available from Paxsenix"))
    }
    
    private fun getQuality(lrc: String): Int {
        if (lrc.isBlank()) return 0
        if (isTtml(lrc)) return lyricsQuality(lrc).ordinal
        val hasWordTimings = (lrc.contains("<") && lrc.contains(">") && (lrc.contains("|") || lrc.contains(":"))) ||
                lrc.contains(Regex("<\\d{1,2}:\\d{2}\\.\\d{2,3}>"))
        
        if (hasWordTimings) return 3
        
        val hasLineTimings = lrc.contains(Regex("\\[\\d\\d:\\d\\d\\.\\d{2,3}\\]")) ||
                lrc.contains(Regex("^\\[bg:.*\\]", RegexOption.MULTILINE))
        
        if (hasLineTimings) return 2
        return 1
    }

    private fun scoreAndFilterResults(
        results: List<SearchResult>,
        title: String,
        artist: String,
        duration: Int,
        filter: ResultFilter,
    ): List<Pair<SearchResult, Double>> {
        val cleanupRegex = Regex("""\s*\(.*?\)|\s*\[.*?\]""")
        
        // Cleaned versions for fuzzy matching
        val cleanedTitle = title.replace(cleanupRegex, "").lowercase().trim()
        val cleanedArtist = cleanArtist(artist).lowercase()
        
        // Track if target has version markers
        val targetIsMixed = title.contains("mixed", ignoreCase = true)
        val targetIsRemix = title.contains("remix", ignoreCase = true)
        
        return results.mapNotNull { result ->
            var score = 0.0
            
            val resultTitle = result.displayName
            val resultArtist = result.displayArtist
            if (filter.rejectsTitle(resultTitle)) return@mapNotNull null
            
            // Result durations are in seconds, like the song's.
            val closeLength = result.duration?.let { duration > 0 && abs(it - duration) <= 2 } == true
            result.duration?.takeIf { duration > 0 }?.let { d ->
                val diff = abs(d - duration)
                when {
                    diff <= 2 -> score += 100 // Excellent match
                    diff <= filter.toleranceSeconds -> score += 50
                    filter.requireDuration -> return@mapNotNull null // Another version (live, edit, mix)
                }
            }
            
            val resultTitleCleaned = resultTitle.replace(cleanupRegex, "").lowercase().trim()
            
            when {
                resultTitleCleaned == cleanedTitle -> score += 80
                filter.exactTitle -> return@mapNotNull null
                resultTitleCleaned.contains(cleanedTitle) || cleanedTitle.contains(resultTitleCleaned) -> score += 40
            }
            
            // Penalize version mismatch
            val resultIsMixed = resultTitle.contains("mixed", ignoreCase = true)
            val resultIsRemix = resultTitle.contains("remix", ignoreCase = true)
            
            if (resultIsMixed && !targetIsMixed) score -= 60
            if (resultIsRemix && !targetIsRemix) score -= 40
            
            val resultArtistLower = resultArtist.lowercase()
            val targetArtistPrimary = cleanedArtist
            
            when {
                resultArtistLower.contains(targetArtistPrimary) -> score += 50
                else -> {
                    val artistWords = targetArtistPrimary.split(Regex("\\s+")).filter { it.length > 2 }
                    if (artistWords.any { resultArtistLower.contains(it) }) {
                        score += 25
                    } else if (filter.matchArtist && !closeLength) {
                        // A near-identical length still tells the song apart when Apple lists the
                        // artist in another script.
                        return@mapNotNull null
                    }
                }
            }
            
            Logger.v("  Score for '${resultTitle}': $score")
            result to score
        }.sortedByDescending { it.second }.filter { it.second > 0 }.take(10)
    }

    private suspend fun fetchLyricsForTrack(id: String): Result<String> = runCatching {
        Logger.d("Fetching lyrics for track ID: $id")
        
        val response = httpClient.get("/apple-music/lyrics") {
            parameter("id", id)
        }.body<LyricsResponse>()
        
        val lyricsType = response.type
        Logger.d("Lyrics response: type=$lyricsType")
        
        // TTML is kept as sent, so Apple's translations and romanization survive.
        if (!response.ttmlContent.isNullOrBlank() && TtmlLyrics.parse(response.ttmlContent).isNotEmpty()) {
            return@runCatching response.ttmlContent
        }

        // Fallback to ELRC formats if TTML failed or is missing
        if (!response.elrcMultiPerson.isNullOrBlank()) {
            Logger.d("Using elrcMultiPerson as fallback")
            return@runCatching response.elrcMultiPerson
        }
        if (!response.elrc.isNullOrBlank()) {
            Logger.d("Using elrc as fallback")
            return@runCatching response.elrc
        }

        if (!response.plain.isNullOrBlank()) {
            Logger.d("Using plain lyrics field")
            return@runCatching response.plain
        }

        if (response.content.isEmpty()) {
            throw IllegalStateException("No lyrics found")
        }
        
        val hasWordLevel = lyricsType == "Syllable"
        Logger.d("Using content array as source, hasWordLevel=$hasWordLevel")

        if (!hasWordLevel) {
            // Non-synced: return as plain text with no timestamps
            val plain = response.content
                .map { line -> line.text.joinToString(" ") { it.text } }
                .filter { it.isNotBlank() }
                .joinToString("\n")
            Logger.d("Generated plain (non-synced) lyrics: ${response.content.size} lines")
            return@runCatching plain
        }

        val lrc = buildString {
            response.content.forEach { line ->
                val timeMs = line.timestamp
                val minutes = timeMs / 1000 / 60
                val seconds = (timeMs / 1000) % 60
                val centiseconds = (timeMs % 1000) / 10

                val agent = when {
                    line.background -> "{bg}"
                    line.oppositeTurn -> "{agent:v2}"
                    else -> "{agent:v1}"
                }

                // A syllable marked part runs into the next one: Japanese is sung one character at a time.
                val lineText = line.text.joinToString("") { if (it.part) it.text else "${it.text} " }.trim()

                if (lineText.isNotBlank()) {
                    appendLine("[${minutes.padZero(2)}:${seconds.padZero(2)}.${centiseconds.padZero(2)}]$agent$lineText")

                    if (line.text.isNotEmpty()) {
                        val wordsData = line.text.joinToString("|") { word ->
                            "${word.text}:${word.timestamp.toDouble() / 1000}:${word.endtime.toDouble() / 1000}"
                        }
                        if (wordsData.isNotEmpty()) {
                            appendLine("<$wordsData>")
                        }
                    }
                }
            }
        }

        Logger.d("Generated ${response.content.size} lines from content array")
        return@runCatching lrc
    }

    suspend fun getAllLyrics(
        title: String,
        artist: String,
        duration: Int,
        album: String? = null,
        callback: (String) -> Unit,
        filter: ResultFilter = ResultFilter(),
    ) {
        val cleanedTitle = cleanTitle(title)
        val cleanedArtist = cleanArtist(artist)

        val searchQueries = listOf(
            "$cleanedTitle $cleanedArtist",
            cleanedTitle
        )

        var plainFallback: String? = null

        var scoredResults: List<Pair<SearchResult, Double>> = emptyList()
        searchLoop@ for (query in searchQueries) {
            val results = search(query)
            if (results.isEmpty()) continue

            val filtered = scoreAndFilterResults(results, title, artist, duration, filter)
            if (filtered.isNotEmpty()) {
                scoredResults = filtered
                break@searchLoop
            }
        }

        val collectedLyrics = mutableListOf<Pair<String, Int>>()

        for ((result, _) in scoredResults.take(5)) {
            Logger.d("Trying lyrics for: ${result.displayName}")
            val lrc = fetchLyricsForTrack(result.id).getOrNull() ?: continue
            if (lrc.isNotEmpty()) {
                val quality = getQuality(lrc)
                collectedLyrics.add(lrc to quality)
                if (quality == 3) break // Found best quality, stop searching
            }
        }

        // Sort by quality descending and callback
        collectedLyrics.sortedByDescending { it.second }.forEach { (lrc, _) ->
            callback(lrc)
        }
    }

    private class AppleTokenManager(private val httpClient: HttpClient) {
        private var cachedToken: String? = null
        private val mutex = Mutex()

        suspend fun getToken(): String = mutex.withLock {
            cachedToken?.let { return it }

            try {
                val mainPageResponse = httpClient.get("https://beta.music.apple.com")
                val mainPageBody = mainPageResponse.bodyAsText()

                val indexJsRegex = Regex("""/assets/index~[^/]+\.js""")
                val indexJsMatch = indexJsRegex.find(mainPageBody)
                    ?: throw Exception("Could not find index JS URL")

                val indexJsUri = indexJsMatch.value

                val indexJsResponse = httpClient.get("https://beta.music.apple.com$indexJsUri")
                val indexJsBody = indexJsResponse.bodyAsText()

                val tokenRegex = Regex("""eyJ[A-Za-z0-9\-_=]+\.[A-Za-z0-9\-_=]+\.[A-Za-z0-9\-_=]+""")
                val tokenMatch = tokenRegex.find(indexJsBody)
                    ?: throw Exception("Could not find token")

                val token = tokenMatch.value
                cachedToken = token
                Logger.d("Fetched new Apple Music token")
                return token
            } catch (e: Exception) {
                Logger.e("Error fetching Apple Music token", e)
                throw Exception("Error fetching Apple Music token: ${e.message}", e)
            }
        }

        fun clearToken() {
            cachedToken = null
            Logger.d("Cleared cached Apple Music token")
        }
    }
}

/** The app's version name, or "Unknown". */
internal expect fun appVersionName(context: PlatformContext): String
