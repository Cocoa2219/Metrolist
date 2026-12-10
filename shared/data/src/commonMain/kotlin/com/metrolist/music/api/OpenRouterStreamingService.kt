/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.api

import com.metrolist.music.constants.OpenRouterDefaultBaseUrl
import co.touchlab.kermit.Logger
import com.metrolist.music.core.ioDispatcher
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.content.TextContent
import io.ktor.http.withCharset
import io.ktor.utils.io.charsets.Charsets
import io.ktor.utils.io.readUTF8Line
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

object OpenRouterStreamingService {
    private val client by lazy {
        HttpClient {
            install(HttpTimeout) {
                connectTimeoutMillis = 30_000
                socketTimeoutMillis = 120_000
            }
        }
    }
    private val jsonMediaType = ContentType.Application.Json.withCharset(Charsets.UTF_8)
    private val json = Json { ignoreUnknownKeys = true }

    fun streamTranslation(
        text: String,
        targetLanguage: String,
        apiKey: String,
        baseUrl: String,
        model: String,
        mode: String,
        customSystemPrompt: String = "",
    ): Flow<StreamChunk> =
        flow {
            if (text.isBlank()) {
                emit(StreamChunk.Error("Input text is empty"))
                return@flow
            }

            try {
                var relaxed = false
                while (true) {
                    val body =
                        buildTranslationRequest(
                            text = text,
                            targetLanguage = targetLanguage,
                            model = model,
                            mode = mode,
                            customSystemPrompt = customSystemPrompt,
                            baseUrl = baseUrl.ifBlank { OpenRouterDefaultBaseUrl },
                            stream = true,
                            relaxed = relaxed,
                        )
                    val retryRelaxed =
                        client
                            .preparePost(baseUrl.ifBlank { OpenRouterDefaultBaseUrl }) {
                                if (apiKey.isNotBlank()) header("Authorization", "Bearer ${apiKey.trim()}")
                                header("HTTP-Referer", "https://github.com/MetrolistGroup/Metrolist")
                                header("X-Title", "Metrolist")
                                setBody(TextContent(body.toString(), jsonMediaType))
                            }.execute { response ->
                                val code = response.status.value
                                if (code !in 200..299) {
                                    val error = apiErrorMessage(response.bodyAsText(), code, response.status.description)
                                    if (!relaxed && isUnsupportedParameters(error)) return@execute true
                                    emit(StreamChunk.Error("Translation failed: $error"))
                                    return@execute false
                                }

                                val content = StringBuilder()
                                val channel = response.bodyAsChannel()
                                while (true) {
                                    val line = channel.readUTF8Line() ?: break
                                    if (!line.startsWith("data: ")) continue
                                    val data = line.removePrefix("data: ")
                                    if (data == "[DONE]") break

                                    runCatching {
                                        json
                                            .parseToJsonElement(data)
                                            .jsonObject["choices"]
                                            ?.jsonArray
                                            ?.getOrNull(0)
                                            ?.jsonObject
                                            ?.get("delta")
                                            ?.jsonObject
                                            ?.get("content")
                                            ?.jsonPrimitive
                                            ?.contentOrNull
                                    }.getOrNull()?.let { chunk ->
                                        content.append(chunk)
                                        emit(StreamChunk.Content(chunk))
                                    }
                                }

                                parseTranslationContent(content.toString(), text.lines().size)
                                    .onSuccess { emit(StreamChunk.Complete(it)) }
                                    .onFailure { emit(StreamChunk.Error(it.message ?: "Parsing failed")) }
                                false
                            }
                    if (!retryRelaxed) return@flow
                    relaxed = true
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.e("Streaming translation failed", error)
                emit(StreamChunk.Error(error.message ?: "Unknown error"))
            }
        }.flowOn(ioDispatcher)

    sealed interface StreamChunk {
        data class Content(
            val text: String,
        ) : StreamChunk

        data class Complete(
            val translatedLines: List<String>,
        ) : StreamChunk

        data class Error(
            val message: String,
        ) : StreamChunk
    }
}
