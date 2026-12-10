/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.api

import com.metrolist.music.core.ioDispatcher
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.content.TextContent
import io.ktor.http.withCharset
import io.ktor.utils.io.charsets.Charsets
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

object DeepLService {
    private val client by lazy {
        HttpClient {
            install(HttpTimeout) {
                connectTimeoutMillis = 30_000
                socketTimeoutMillis = 90_000
            }
        }
    }
    private val JSON = ContentType.Application.Json.withCharset(Charsets.UTF_8)

    // org.json optString semantics: missing -> "", primitives (incl. null -> "null") stringified
    private fun JsonElement?.optString() = (this as? JsonPrimitive)?.content ?: this?.toString().orEmpty()

    suspend fun translate(
        text: String,
        targetLanguage: String,
        apiKey: String,
        formality: String = "default",
        maxRetries: Int = 3
    ): Result<List<String>> = withContext(ioDispatcher) {
        var currentAttempt = 0
        
        // Validate input
        if (text.isBlank()) {
            return@withContext Result.failure(Exception("Input text is empty"))
        }
        
        val lines = text.lines()
        val lineCount = lines.size
        
        // DeepL language codes (uppercase)
        val deeplLangCode = when (targetLanguage.lowercase()) {
            "zh", "zh-cn", "zh-hans" -> "ZH"
            "zh-tw", "zh-hant" -> "ZH"
            "en", "en-us" -> "EN-US"
            "en-gb" -> "EN-GB"
            "pt", "pt-pt" -> "PT-PT"
            "pt-br" -> "PT-BR"
            else -> targetLanguage.uppercase().take(2)
        }
        
        // Determine if using free or pro API
        val baseUrl = if (apiKey.endsWith(":fx")) {
            "https://api-free.deepl.com/v2/translate"
        } else {
            "https://api.deepl.com/v2/translate"
        }
        
        while (currentAttempt < maxRetries) {
            try {
                val jsonBody = buildJsonObject {
                    putJsonArray("text") {
                        lines.forEach { add(it) }
                    }
                    put("target_lang", deeplLangCode)
                    if (formality != "default") {
                        put("formality", formality)
                    }
                    put("preserve_formatting", true)
                }

                val response = client.post(baseUrl) {
                    header("Authorization", "DeepL-Auth-Key ${apiKey.trim()}")
                    setBody(TextContent(jsonBody.toString(), JSON))
                }
                val responseBody = response.bodyAsText()
                val code = response.status.value

                if (code !in 200..299) {
                    // Retry on server errors (5xx)
                    if (code >= 500) {
                        currentAttempt++
                        kotlinx.coroutines.delay(1000L * currentAttempt)
                        continue
                    }
                    
                    val errorMsg = try {
                        Json.parseToJsonElement(responseBody).jsonObject["message"].optString()
                    } catch (e: Exception) {
                        "HTTP $code: ${response.status.description}"
                    }
                    return@withContext Result.failure(Exception("Translation failed: $errorMsg"))
                }

                val translations = Json.parseToJsonElement(responseBody).jsonObject["translations"] as? JsonArray
                if (translations != null && translations.isNotEmpty()) {
                    val translatedLines = translations.map { it.jsonObject["text"].optString() }
                    
                    if (translatedLines.size == lineCount) {
                        return@withContext Result.success(translatedLines)
                    } else if (translatedLines.size > lineCount) {
                        return@withContext Result.success(translatedLines.take(lineCount))
                    } else {
                        val paddedLines = translatedLines.toMutableList()
                        while (paddedLines.size < lineCount) {
                            paddedLines.add("")
                        }
                        return@withContext Result.success(paddedLines)
                    }
                }
            } catch (e: Exception) {
                if (currentAttempt == maxRetries - 1) {
                    return@withContext Result.failure(e)
                }
            }
            currentAttempt++
            kotlinx.coroutines.delay(1000L * currentAttempt)
        }
        return@withContext Result.failure(Exception("Max retries exceeded"))
    }
}
