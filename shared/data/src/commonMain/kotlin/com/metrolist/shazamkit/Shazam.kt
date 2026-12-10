package com.metrolist.shazamkit

import com.metrolist.shazamkit.models.RecognitionResult
import com.metrolist.shazamkit.models.ShazamRequestJson
import com.metrolist.shazamkit.models.ShazamResponseJson
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import co.touchlab.kermit.Logger
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import com.metrolist.music.core.currentTimeMillis
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.random.Random

@OptIn(ExperimentalUuidApi::class)
object Shazam {
    private const val TAG = "ShazamApi"
    private const val MIN_REQUEST_INTERVAL_MS = 1000L
    private const val MAX_RETRIES = 3
    private const val INITIAL_RETRY_DELAY_MS = 2000L
    private const val CACHE_DURATION_MS = 300000L

    private var lastRequestTime = 0L
    private val requestMutex = Mutex()
    private val cacheLock = SynchronizedObject()
    private val resultCache = mutableMapOf<String, CachedResult>()

    private val client by lazy {
        HttpClient {
            install(ContentNegotiation) {
                json(
                    Json {
                        isLenient = true
                        ignoreUnknownKeys = true
                        encodeDefaults = true
                    },
                )
            }
            expectSuccess = false

            install(HttpTimeout) {
                requestTimeoutMillis = 30_000
            }
        }
    }

    private val userAgents =
        listOf(
            "Dalvik/2.1.0 (Linux; U; Android 5.0.2; VS980 4G Build/LRX22G)",
            "Dalvik/1.6.0 (Linux; U; Android 4.4.2; SM-T210 Build/KOT49H)",
            "Dalvik/2.1.0 (Linux; U; Android 5.1.1; SM-P905V Build/LMY47X)",
            "Dalvik/2.1.0 (Linux; U; Android 6.0.1; SM-G920F Build/MMB29K)",
            "Dalvik/2.1.0 (Linux; U; Android 5.0; SM-G900F Build/LRX21T)",
        )

    private val timezones =
        listOf(
            "Europe/Paris",
            "Europe/London",
            "America/New_York",
            "America/Los_Angeles",
            "Asia/Tokyo",
            "Asia/Dubai",
        )

    suspend fun recognize(
        signature: String,
        sampleDurationMs: Long,
    ): Result<RecognitionResult> {
        val cacheKey = generateCacheKey(signature)
        getCachedResult(cacheKey)?.let { return Result.success(it) }

        return try {
            Result.success(
                requestMutex.withLock {
                    getCachedResult(cacheKey) ?: executeRequest(signature, sampleDurationMs).also { cacheResult(cacheKey, it) }
                },
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (exception: Exception) {
            Result.failure(exception)
        }
    }

    fun clearCache() = synchronized(cacheLock) { resultCache.clear() }

    private suspend fun executeRequest(
        signature: String,
        sampleDurationMs: Long,
    ): RecognitionResult {
        var lastException: Exception? = null

        for (attempt in 0 until MAX_RETRIES) {
            try {
                enforceRateLimit()

                return performRecognition(signature, sampleDurationMs).also {
                    Logger.d("Request succeeded on attempt ${attempt + 1}", tag = TAG)
                }
            } catch (e: Exception) {
                lastException = e
                Logger.w("Request failed on attempt ${attempt + 1}/$MAX_RETRIES: ${e.message}", e, TAG)

                if (e.message?.contains("429") == true ||
                    e.message?.contains("Too many requests", ignoreCase = true) == true
                ) {
                    if (attempt < MAX_RETRIES - 1) {
                        val delayTime = calculateBackoffDelay(attempt)
                        Logger.d("Rate limited, retrying in ${delayTime}ms (attempt ${attempt + 2}/$MAX_RETRIES)", tag = TAG)
                        delay(delayTime)
                        continue
                    }
                } else {
                    throw e
                }
            }
        }

        throw lastException ?: Exception("Recognition failed after $MAX_RETRIES attempts")
    }

    /**
     * Perform actual recognition request
     */
    private suspend fun performRecognition(
        signature: String,
        sampleDurationMs: Long,
    ): RecognitionResult {
        val timestamp = currentTimeMillis() / 1000
        val uuid1 = Uuid.random().toString().uppercase()
        val uuid2 = Uuid.random().toString()

        val request =
            ShazamRequestJson(
                geolocation =
                    ShazamRequestJson.Geolocation(
                        altitude = Random.nextDouble() * 400 + 100,
                        latitude = Random.nextDouble() * 180 - 90,
                        longitude = Random.nextDouble() * 360 - 180,
                    ),
                signature =
                    ShazamRequestJson.Signature(
                        samplems = sampleDurationMs,
                        timestamp = timestamp,
                        uri = signature,
                    ),
                timestamp = timestamp,
                timezone = timezones.random(),
            )

        Logger.d("Sending recognition request to Shazam API", tag = TAG)
        val response =
            client.post("https://amp.shazam.com/discovery/v5/en/US/android/-/tag/$uuid1/$uuid2") {
                parameter("sync", "true")
                parameter("webv3", "true")
                parameter("sampling", "true")
                parameter("connected", "")
                parameter("shazamapiversion", "v3")
                parameter("sharehub", "true")
                parameter("video", "v3")
                header("User-Agent", userAgents.random())
                header("Content-Language", "en_US")
                contentType(ContentType.Application.Json)
                setBody(request)
            }

        if (!response.status.isSuccess()) {
            val statusCode = response.status.value
            Logger.w("Shazam API returned HTTP $statusCode", tag = TAG)
            when (statusCode) {
                429 -> throw Exception("Too many requests")
                404 -> throw Exception("No match found")
                in 500..599 -> throw Exception("Shazam service temporarily unavailable")
                else -> throw Exception("Recognition failed (error $statusCode)")
            }
        }

        val shazamResponse = response.body<ShazamResponseJson>()
        Logger.d("Shazam API response received, hasTrack=${shazamResponse.track != null}", tag = TAG)
        return shazamResponse.toRecognitionResult()
            ?: throw Exception("No match found")
    }

    /**
     * Enforce minimum time between requests
     */
    private suspend fun enforceRateLimit() {
        val currentTime = currentTimeMillis()
        val timeSinceLastRequest = currentTime - lastRequestTime

        if (timeSinceLastRequest < MIN_REQUEST_INTERVAL_MS) {
            val delayTime = MIN_REQUEST_INTERVAL_MS - timeSinceLastRequest
            delay(delayTime)
        }

        lastRequestTime = currentTimeMillis()
    }

    /**
     * Calculate delay using Exponential Backoff
     */
    private fun calculateBackoffDelay(attempt: Int): Long = INITIAL_RETRY_DELAY_MS * (1 shl attempt)

    /**
     * Generate cache key
     */
    private fun generateCacheKey(signature: String): String = signature.hashCode().toString()

    /**
     * Get result from cache
     */
    private fun getCachedResult(key: String): RecognitionResult? = synchronized(cacheLock) {
        val cached = resultCache[key] ?: return null
        val currentTime = currentTimeMillis()

        if (currentTime - cached.timestamp > CACHE_DURATION_MS) {
            resultCache.remove(key)
            return null
        }

        cached.result
    }

    /**
     * Cache result
     */
    private fun cacheResult(
        key: String,
        result: RecognitionResult,
    ) = synchronized(cacheLock) {
        resultCache[key] =
            CachedResult(
                timestamp = currentTimeMillis(),
                result = result,
            )
        Logger.d("Result cached for key=$key (cache size=${resultCache.size})", tag = TAG)

        cleanupCache()
    }

    /**
     * Cleanup expired cache entries
     */
    private fun cleanupCache() {
        if (resultCache.size < 100) return
        Logger.d("Cache cleanup: ${resultCache.size} entries, pruning expired", tag = TAG)
        
        val currentTime = currentTimeMillis()
        resultCache.values.removeAll { currentTime - it.timestamp > CACHE_DURATION_MS }
    }

    /**
     * Convert Shazam response to internal model
     */
    private fun ShazamResponseJson.toRecognitionResult(): RecognitionResult? {
        val track = this.track ?: return null

        val songSection = track.sections?.find { it?.type == "SONG" }
        val metadata = songSection?.metadata
        val album = metadata?.find { it?.title == "Album" }?.text
        val label = metadata?.find { it?.title == "Label" }?.text
        val releaseDate = metadata?.find { it?.title == "Released" }?.text

        val lyricsSection = track.sections?.find { it?.type == "LYRICS" }
        val lyrics = lyricsSection?.text

        val appleAction =
            track.hub
                ?.options
                ?.firstOrNull {
                    it?.providername?.contains("apple", ignoreCase = true) == true
                }?.actions
                ?.firstOrNull()

        val spotifyProvider =
            track.hub?.providers?.find {
                it?.caption?.contains("spotify", ignoreCase = true) == true
            }

        val youtubeAction =
            track.hub
                ?.options
                ?.find {
                    it?.type?.contains("video", ignoreCase = true) == true
                }?.actions
                ?.firstOrNull()

        val youtubeVideoId =
            youtubeAction?.uri?.let { uri ->
                uri.substringAfterLast("v=", "").takeIf { it.isNotEmpty() }
                    ?: uri.substringAfterLast("/", "").takeIf { it.isNotEmpty() && it.length == 11 }
            }

        return RecognitionResult(
            trackId = track.key ?: tagid ?: "",
            title = track.title ?: "",
            artist = track.subtitle ?: "",
            album = album,
            coverArtUrl = track.images?.coverart,
            coverArtHqUrl = track.images?.coverarthq,
            genre = track.genres?.primary,
            releaseDate = releaseDate,
            label = label,
            lyrics = lyrics,
            shazamUrl = track.url,
            appleMusicUrl = appleAction?.uri,
            spotifyUrl = spotifyProvider?.actions?.firstOrNull()?.uri,
            isrc = track.isrc,
            youtubeVideoId = youtubeVideoId,
        )
    }

    private data class CachedResult(
        val timestamp: Long,
        val result: RecognitionResult,
    )
}
