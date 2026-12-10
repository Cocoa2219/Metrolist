package com.metrolist.music.utils

import androidx.datastore.core.IOException
import co.touchlab.kermit.Logger
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.ArtistConjunctions
import com.metrolist.innertube.models.YouTubeLocale
import com.metrolist.kugou.KuGou
import com.metrolist.lastfm.LastFM
import com.metrolist.music.constants.AppLanguageKey
import com.metrolist.music.constants.ChineseReading
import com.metrolist.music.constants.ChineseReadingKey
import com.metrolist.music.constants.ContentCountryKey
import com.metrolist.music.constants.ContentLanguageKey
import com.metrolist.music.constants.CountryCodeToName
import com.metrolist.music.constants.DataSyncIdKey
import com.metrolist.music.constants.InnerTubeAuthUserKey
import com.metrolist.music.constants.InnerTubeCookieKey
import com.metrolist.music.constants.LanguageCodeToName
import com.metrolist.music.constants.LastFMSessionKey
import com.metrolist.music.constants.SYSTEM_DEFAULT
import com.metrolist.music.constants.UseLoginForBrowse
import com.metrolist.music.constants.VisitorDataKey
import com.metrolist.music.core.LocaleInfo
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.ioDispatcher
import com.metrolist.music.core.localeForLanguageTag
import com.metrolist.music.core.systemLocale
import com.metrolist.music.extensions.toEnum
import com.metrolist.music.lyrics.LyricsPhonetics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Applies the stored content and account-independent settings to the API clients; run once at launch. */
suspend fun initializeSettings(
    context: PlatformContext,
    lastFmApiKey: String,
    lastFmSecret: String,
    artistConjunctions: List<String>,
) {
    val settings = context.dataStore.data.first()
    val locale = systemLocale()

    ArtistConjunctions.conjunctions = artistConjunctions

    YouTube.locale =
        YouTubeLocale(
            gl =
                settings[ContentCountryKey]?.takeIf { it != SYSTEM_DEFAULT }
                    ?: locale.country.takeIf { it in CountryCodeToName }
                    ?: "US",
            hl =
                settings[ContentLanguageKey]?.takeIf { it != SYSTEM_DEFAULT }
                    ?: locale.language.takeIf { it in LanguageCodeToName }
                    ?: "en",
        )

    // ponytail: never true, a language code has no region; kept as App.kt had it, compare languageTag to fix.
    if (locale.language == "zh-TW") {
        KuGou.useTraditionalChinese = true
    }

    LastFM.initialize(apiKey = lastFmApiKey, secret = lastFmSecret)

    YouTube.useLoginForBrowse = settings[UseLoginForBrowse] ?: true
}

/**
 * Keeps the API clients in step with the stored settings for as long as [scope] lives.
 * [onInvalidCookie] runs when the stored cookie cannot be parsed.
 */
fun observeSettings(
    context: PlatformContext,
    scope: CoroutineScope,
    onInvalidCookie: suspend () -> Unit,
) {
    val dataStore = context.dataStore

    scope.launch {
        dataStore.data
            .map { it[ChineseReadingKey].toEnum(ChineseReading.MANDARIN) }
            .distinctUntilChanged()
            .collect { LyricsPhonetics.chineseReading = it }
    }

    scope.launch(ioDispatcher) {
        dataStore.data
            .map { it[VisitorDataKey] }
            .distinctUntilChanged()
            .collect { visitorData ->
                YouTube.visitorData = visitorData?.takeIf { it != "null" }
                    ?: YouTube.visitorData().getOrNull()?.also { newVisitorData ->
                        try {
                            context.safeDataStoreEdit { settings ->
                                settings[VisitorDataKey] = newVisitorData
                            }
                        } catch (e: IOException) {
                            Logger.e(e) { "DataStore write failed for visitor data" }
                            reportException(e)
                        }
                    }
            }
    }

    scope.launch(ioDispatcher) {
        dataStore.data
            .map { it[DataSyncIdKey] }
            .distinctUntilChanged()
            .collect { dataSyncId ->
                YouTube.dataSyncId =
                    dataSyncId?.let {
                        it.takeIf { !it.contains("||") }
                            ?: it.takeIf { it.endsWith("||") }?.substringBefore("||")
                            ?: it.substringAfter("||")
                    }
            }
    }

    scope.launch(ioDispatcher) {
        dataStore.data
            .map { it[InnerTubeAuthUserKey] ?: "0" }
            .distinctUntilChanged()
            .collect { authUser ->
                YouTube.authUser = authUser
            }
    }

    scope.launch(ioDispatcher) {
        dataStore.data
            .map { it[InnerTubeCookieKey] }
            .distinctUntilChanged()
            .collect { cookie ->
                try {
                    YouTube.cookie = cookie
                } catch (e: Exception) {
                    Logger.e(e) { "Could not parse cookie. Clearing existing cookie." }
                    onInvalidCookie()
                }
            }
    }

    scope.launch(ioDispatcher) {
        dataStore.data
            .map { it[LastFMSessionKey] }
            .distinctUntilChanged()
            .collect { session ->
                try {
                    LastFM.sessionKey = session
                } catch (e: Exception) {
                    Logger.e { "Error while loading last.fm session key. ${e.message}" }
                }
            }
    }

    scope.launch(ioDispatcher) {
        dataStore.data
            .map { Triple(it[ContentCountryKey], it[ContentLanguageKey], it[AppLanguageKey]) }
            .distinctUntilChanged()
            .collect { (contentCountry, contentLanguage, appLanguage) ->
                val systemLocale = systemLocale()
                YouTube.locale =
                    youTubeLocale(
                        contentCountry = contentCountry,
                        contentLanguage = contentLanguage,
                        appLocale =
                            appLanguage
                                ?.takeUnless { it == SYSTEM_DEFAULT }
                                ?.let(::localeForLanguageTag)
                                ?: systemLocale,
                        systemLocale = systemLocale,
                    )
            }
    }
}

internal fun youTubeLocale(
    contentCountry: String?,
    contentLanguage: String?,
    appLocale: LocaleInfo,
    systemLocale: LocaleInfo,
) = YouTubeLocale(
    gl =
        contentCountry?.takeIf { it != SYSTEM_DEFAULT }
            ?: appLocale.country.takeIf { it in CountryCodeToName }
            ?: systemLocale.country.takeIf { it in CountryCodeToName }
            ?: "US",
    hl =
        contentLanguage?.takeIf { it != SYSTEM_DEFAULT }
            ?: appLocale.languageTag.takeIf { it in LanguageCodeToName }
            ?: appLocale.language.takeIf { it in LanguageCodeToName }
            ?: "en",
)
