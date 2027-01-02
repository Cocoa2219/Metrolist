package com.metrolist.music.ios

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import co.touchlab.kermit.Logger
import com.metrolist.lastfm.LastFM
import com.metrolist.music.constants.AiProviderKey
import com.metrolist.music.constants.ChineseReadingKey
import com.metrolist.music.constants.DeeplApiKey
import com.metrolist.music.constants.DeeplFormalityKey
import com.metrolist.music.constants.OpenRouterApiKey
import com.metrolist.music.constants.OpenRouterBaseUrlKey
import com.metrolist.music.constants.OpenRouterDefaultBaseUrl
import com.metrolist.music.constants.OpenRouterDefaultModel
import com.metrolist.music.constants.OpenRouterModelKey
import com.metrolist.music.constants.TranslateLanguageKey
import com.metrolist.music.constants.TranslateModeKey
import com.metrolist.music.constants.LyricsFuriganaKey
import com.metrolist.music.constants.AccompanistAdditiveBlendKey
import com.metrolist.music.constants.AccompanistAutoResumeDefault
import com.metrolist.music.constants.AccompanistAutoResumeKey
import com.metrolist.music.constants.AccompanistBlurKey
import com.metrolist.music.constants.AccompanistBlurStrengthDefault
import com.metrolist.music.constants.AccompanistBlurStrengthKey
import com.metrolist.music.constants.AccompanistFocusPositionDefault
import com.metrolist.music.constants.AccompanistFocusPositionKey
import com.metrolist.music.constants.AccompanistFontSizeKey
import com.metrolist.music.constants.AccompanistItemSpacingDefault
import com.metrolist.music.constants.AccompanistItemSpacingKey
import com.metrolist.music.constants.AccompanistLineHeightDefault
import com.metrolist.music.constants.AccompanistLineHeightKey
import com.metrolist.music.constants.AccompanistLyricsKey
import com.metrolist.music.constants.AccompanistScrollDurationDefault
import com.metrolist.music.constants.AccompanistScrollDurationKey
import com.metrolist.music.constants.AccompanistSungLineOpacityDefault
import com.metrolist.music.constants.AccompanistSungLineOpacityKey
import com.metrolist.music.constants.AddToPlaylistPosition
import com.metrolist.music.constants.AddToPlaylistPositionKey
import com.metrolist.music.constants.AudioNormalizationKey
import com.metrolist.music.constants.AudioQuality
import com.metrolist.music.constants.AudioQualityKey
import com.metrolist.music.constants.AutoLoadMoreKey
import com.metrolist.music.constants.AutoDownloadOnLikeKey
import com.metrolist.music.constants.AutoSkipNextOnErrorKey
import com.metrolist.music.constants.ConnectDeviceNameKey
import com.metrolist.music.constants.ConnectEnabledKey
import com.metrolist.music.constants.ConnectRelayEnabledKey
import com.metrolist.music.constants.ConnectRelayUrlKey
import com.metrolist.music.constants.ContentCountryKey
import com.metrolist.music.constants.ContentLanguageKey
import com.metrolist.music.constants.CountryCodeToName
import com.metrolist.music.constants.CrossfadeDurationKey
import com.metrolist.music.constants.CrossfadeEnabledKey
import com.metrolist.music.constants.CrossfadeGaplessKey
import com.metrolist.music.constants.DarkModeKey
import com.metrolist.music.constants.DefaultOpenTabKey
import com.metrolist.music.constants.DynamicBackgroundBeatKey
import com.metrolist.music.constants.DynamicBackgroundBeatStrengthDefault
import com.metrolist.music.constants.DynamicBackgroundBeatStrengthKey
import com.metrolist.music.constants.DynamicBackgroundBlurDefault
import com.metrolist.music.constants.DynamicBackgroundBlurKey
import com.metrolist.music.constants.DynamicBackgroundBrightnessDefault
import com.metrolist.music.constants.DynamicBackgroundBrightnessKey
import com.metrolist.music.constants.DynamicBackgroundSaturationDefault
import com.metrolist.music.constants.DynamicBackgroundSaturationKey
import com.metrolist.music.constants.DynamicBackgroundSpeedDefault
import com.metrolist.music.constants.DynamicBackgroundSpeedKey
import com.metrolist.music.constants.DynamicBackgroundWarpDefault
import com.metrolist.music.constants.DynamicBackgroundWarpKey
import com.metrolist.music.constants.EnableAmllKey
import com.metrolist.music.constants.EnableBetterLyricsKey
import com.metrolist.music.constants.EnableKugouKey
import com.metrolist.music.constants.EnableLastFMScrobblingKey
import com.metrolist.music.constants.EnableLrcLibKey
import com.metrolist.music.constants.EnableLrcMuxKey
import com.metrolist.music.constants.EnableLrcRedKey
import com.metrolist.music.constants.EnableLyricsPlus
import com.metrolist.music.constants.EnablePaxsenixKey
import com.metrolist.music.constants.EnableSongCacheKey
import com.metrolist.music.constants.EnableUnisonKey
import com.metrolist.music.constants.EnableZemerKey
import com.metrolist.music.constants.GridItemSize
import com.metrolist.music.constants.GridItemsSizeKey
import com.metrolist.music.constants.HideExplicitKey
import com.metrolist.music.constants.HideVideoSongsKey
import com.metrolist.music.constants.HideYoutubeShortsKey
import com.metrolist.music.constants.KeepScreenOn
import com.metrolist.music.constants.LanguageCodeToName
import com.metrolist.music.constants.LastFMUseNowPlaying
import com.metrolist.music.constants.LastFMUseSendLikes
import com.metrolist.music.constants.LastFMUsernameKey
import com.metrolist.music.constants.ListenTogetherAutoApprovalKey
import com.metrolist.music.constants.ListenTogetherAutoApproveSuggestionsKey
import com.metrolist.music.constants.ListenTogetherServerUrlKey
import com.metrolist.music.constants.ListenTogetherSyncVolumeKey
import com.metrolist.music.constants.ListenTogetherUsernameKey
import com.metrolist.music.constants.LyricsAnimationStyle
import com.metrolist.music.constants.LyricsAnimationStyleKey
import com.metrolist.music.constants.LyricsClickKey
import com.metrolist.music.constants.LyricsGlowEffectKey
import com.metrolist.music.constants.LyricsLineSpacingKey
import com.metrolist.music.constants.LyricsProviderOrderKey
import com.metrolist.music.constants.LyricsRomanizeCyrillicByLineKey
import com.metrolist.music.constants.LyricsRomanizeList
import com.metrolist.music.constants.LyricsScrollKey
import com.metrolist.music.constants.LyricsTextPositionKey
import com.metrolist.music.constants.LyricsTextSizeKey
import com.metrolist.music.constants.MaxImageCacheSizeKey
import com.metrolist.music.constants.MaxSongCacheSizeKey
import com.metrolist.music.constants.PauseListenHistoryKey
import com.metrolist.music.constants.PauseSearchHistoryKey
import com.metrolist.music.constants.PersistentQueueKey
import com.metrolist.music.constants.PlayerBackgroundStyle
import com.metrolist.music.constants.PlayerBackgroundStyleKey
import com.metrolist.music.constants.QuickPicks
import com.metrolist.music.constants.QuickPicksKey
import com.metrolist.music.constants.RandomizeHomeOrderKey
import com.metrolist.music.constants.RememberShuffleAndRepeatKey
import com.metrolist.music.constants.RespectAgentPositioningKey
import com.metrolist.music.constants.SYSTEM_DEFAULT
import com.metrolist.music.constants.ScrobbleDelayPercentKey
import com.metrolist.music.constants.ScrobbleDelaySecondsKey
import com.metrolist.music.constants.ScrobbleMinSongDurationKey
import com.metrolist.music.constants.ShowArtistDescriptionKey
import com.metrolist.music.constants.ShowArtistSubscriberCountKey
import com.metrolist.music.constants.ShowCachedPlaylistKey
import com.metrolist.music.constants.ShowDownloadedPlaylistKey
import com.metrolist.music.constants.ShowLikedPlaylistKey
import com.metrolist.music.constants.ShowMonthlyListenersKey
import com.metrolist.music.constants.ShowTopPlaylistKey
import com.metrolist.music.constants.SimilarContent
import com.metrolist.music.constants.SleepTimerFadeOutKey
import com.metrolist.music.constants.SleepTimerStopAfterCurrentSongKey
import com.metrolist.music.constants.SongSortDescendingKey
import com.metrolist.music.constants.SongSortType
import com.metrolist.music.constants.SongSortTypeKey
import com.metrolist.music.constants.SwipeThumbnailKey
import com.metrolist.music.constants.SwipeToRemoveSongKey
import com.metrolist.music.constants.SwipeToSongKey
import com.metrolist.music.constants.TopSize
import com.metrolist.music.constants.YtmSyncKey
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.ioDispatcher
import com.metrolist.music.listentogether.ListenTogetherServers
import com.metrolist.music.lyrics.LyricsProviderRegistry
import com.metrolist.music.playback.DownloadAudioQualityKey
import com.metrolist.music.playback.IosPlayerController
import com.metrolist.music.playback.LongVideosKey
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.safeDataStoreEdit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

// The settings the iOS app shows, on the preference keys Android uses. The defaults are the ones
// Android's readers fall back to, so that the shared code and the screen agree on an unset value.

enum class BoolSetting(internal val key: Preferences.Key<Boolean>, internal val default: Boolean) {
    SWIPE_THUMBNAIL(SwipeThumbnailKey, true),
    SWIPE_SONG_TO_ADD(SwipeToSongKey, false),
    SWIPE_SONG_TO_REMOVE(SwipeToRemoveSongKey, false),
    SHOW_LIKED_PLAYLIST(ShowLikedPlaylistKey, true),
    SHOW_DOWNLOADED_PLAYLIST(ShowDownloadedPlaylistKey, true),
    SHOW_CACHED_PLAYLIST(ShowCachedPlaylistKey, true),
    SHOW_TOP_PLAYLIST(ShowTopPlaylistKey, true),
    CROSSFADE(CrossfadeEnabledKey, false),
    CROSSFADE_GAPLESS(CrossfadeGaplessKey, true),
    AUDIO_NORMALIZATION(AudioNormalizationKey, true),
    PERSISTENT_QUEUE(PersistentQueueKey, true),
    AUTO_LOAD_MORE(AutoLoadMoreKey, true),
    SIMILAR_CONTENT(SimilarContent, true),
    REMEMBER_SHUFFLE_AND_REPEAT(RememberShuffleAndRepeatKey, true),
    // On by default on iOS only.
    AUTO_SKIP_NEXT_ON_ERROR(AutoSkipNextOnErrorKey, true),
    AUTO_DOWNLOAD_ON_LIKE(AutoDownloadOnLikeKey, false),
    KEEP_SCREEN_ON(KeepScreenOn, false),
    HIDE_EXPLICIT(HideExplicitKey, false),
    HIDE_VIDEO_SONGS(HideVideoSongsKey, false),
    HIDE_YOUTUBE_SHORTS(HideYoutubeShortsKey, false),
    RANDOMIZE_HOME_ORDER(RandomizeHomeOrderKey, true),
    SHOW_ARTIST_DESCRIPTION(ShowArtistDescriptionKey, true),
    SHOW_ARTIST_SUBSCRIBER_COUNT(ShowArtistSubscriberCountKey, true),
    SHOW_MONTHLY_LISTENERS(ShowMonthlyListenersKey, true),
    ENABLE_LRCLIB(EnableLrcLibKey, true),
    ENABLE_KUGOU(EnableKugouKey, true),
    ENABLE_BETTER_LYRICS(EnableBetterLyricsKey, true),
    ENABLE_PAXSENIX(EnablePaxsenixKey, true),
    /** Off as LyricsHelper reads it; Android's settings screen shows it on until it is set. */
    ENABLE_LYRICS_PLUS(EnableLyricsPlus, false),
    ENABLE_ZEMER(EnableZemerKey, true),
    ENABLE_AMLL(EnableAmllKey, true),
    ENABLE_UNISON(EnableUnisonKey, true),
    ENABLE_LRCMUX(EnableLrcMuxKey, true),
    ENABLE_LRCRED(EnableLrcRedKey, true),
    LYRICS_CLICK(LyricsClickKey, true),
    LYRICS_SCROLL(LyricsScrollKey, true),
    LYRICS_GLOW(LyricsGlowEffectKey, false),
    LYRICS_ROMANIZE_CYRILLIC_BY_LINE(LyricsRomanizeCyrillicByLineKey, false),
    LYRICS_FURIGANA(LyricsFuriganaKey, true),
    /** On by default on iOS only: the iOS lyrics view is the Accompanist port (item 69); Android keeps its own default. */
    ACCOMPANIST_LYRICS(AccompanistLyricsKey, true),
    ACCOMPANIST_BLUR(AccompanistBlurKey, true),
    ACCOMPANIST_ADDITIVE_BLEND(AccompanistAdditiveBlendKey, true),
    RESPECT_AGENT_POSITIONING(RespectAgentPositioningKey, true),
    PAUSE_LISTEN_HISTORY(PauseListenHistoryKey, false),
    PAUSE_SEARCH_HISTORY(PauseSearchHistoryKey, false),
    ENABLE_SONG_CACHE(EnableSongCacheKey, true),
    LASTFM_SCROBBLING(EnableLastFMScrobblingKey, false),
    LASTFM_NOW_PLAYING(LastFMUseNowPlaying, false),
    LASTFM_SEND_LIKES(LastFMUseSendLikes, false),
    DYNAMIC_BACKGROUND_BEAT(DynamicBackgroundBeatKey, false),
    LISTEN_TOGETHER_AUTO_APPROVE_JOINS(ListenTogetherAutoApprovalKey, false),
    LISTEN_TOGETHER_AUTO_APPROVE_SUGGESTIONS(ListenTogetherAutoApproveSuggestionsKey, false),
    LISTEN_TOGETHER_SYNC_VOLUME(ListenTogetherSyncVolumeKey, true),
    CONNECT_ENABLED(ConnectEnabledKey, false),
    CONNECT_RELAY_ENABLED(ConnectRelayEnabledKey, false),
    YTM_SYNC(YtmSyncKey, true),
    SLEEP_TIMER_STOP_AFTER_CURRENT_SONG(SleepTimerStopAfterCurrentSongKey, false),
    SLEEP_TIMER_FADE_OUT(SleepTimerFadeOutKey, false),

    /** The order of the liked and downloaded songs, as on Android. */
    SONG_SORT_DESCENDING(SongSortDescendingKey, true),
}

/**
 * Enum-valued settings hold the Android enum's constant name. DarkMode (ON, OFF, AUTO), NavigationTab
 * (HOME, SEARCH, LIBRARY) and LyricsPosition (LEFT, CENTER, RIGHT) are declared in the Android app only.
 */
enum class TextSetting(internal val key: Preferences.Key<String>, internal val default: String) {
    DARK_MODE(DarkModeKey, "AUTO"),

    /** ASK, SPLIT or KEEP: what becomes of a long video whose songs are known. iOS only. */
    LONG_VIDEOS(LongVideosKey, "ASK"),
    DEFAULT_OPEN_TAB(DefaultOpenTabKey, "HOME"),
    GRID_ITEM_SIZE(GridItemsSizeKey, GridItemSize.BIG.name),
    // Dynamic by default on iOS only.
    PLAYER_BACKGROUND_STYLE(PlayerBackgroundStyleKey, PlayerBackgroundStyle.DYNAMIC.name),
    CONTENT_LANGUAGE(ContentLanguageKey, SYSTEM_DEFAULT),
    CONTENT_COUNTRY(ContentCountryKey, SYSTEM_DEFAULT),
    QUICK_PICKS(QuickPicksKey, QuickPicks.QUICK_PICKS.name),
    ADD_TO_PLAYLIST_POSITION(AddToPlaylistPositionKey, AddToPlaylistPosition.BEGINNING.name),

    /** The length of the My Top playlist, 1 to 100, kept as text as on Android. */
    TOP_SIZE(TopSize, "50"),
    // The iOS lyrics are set left, as in Apple Music; Android centres them.
    LYRICS_TEXT_POSITION(LyricsTextPositionKey, "LEFT"),
    LYRICS_ANIMATION_STYLE(LyricsAnimationStyleKey, LyricsAnimationStyle.APPLE.name),

    /** Provider names joined by commas; empty is LyricsProviderRegistry's default order. */
    LYRICS_PROVIDER_ORDER(LyricsProviderOrderKey, ""),

    /** Android's "Language:true" pairs joined by commas; a language not listed is on. */
    LYRICS_ROMANIZE_LIST(LyricsRomanizeList, ""),

    /** A [com.metrolist.music.constants.ChineseReading] name: how Han characters are read. */
    CHINESE_READING(ChineseReadingKey, "MANDARIN"),

    /** AI lyrics translation, with Android's keys and defaults; set the provider with [setAiProvider]. */
    AI_PROVIDER(AiProviderKey, "OpenRouter"),
    AI_API_KEY(OpenRouterApiKey, ""),
    AI_BASE_URL(OpenRouterBaseUrlKey, OpenRouterDefaultBaseUrl),
    AI_MODEL(OpenRouterModelKey, OpenRouterDefaultModel),

    /** A language code, such as "en". */
    TRANSLATE_LANGUAGE(TranslateLanguageKey, "en"),

    /** Literal (the meaning) or Transcribed (the sound, in the target script). */
    TRANSLATE_MODE(TranslateModeKey, "Literal"),
    DEEPL_API_KEY(DeeplApiKey, ""),

    /** default, more or less. */
    DEEPL_FORMALITY(DeeplFormalityKey, "default"),
    LISTEN_TOGETHER_USERNAME(ListenTogetherUsernameKey, ""),

    /** Empty when logged out. Written by [lastFmLogin] and [lastFmLogout] together with the session, never by a settings row. */
    LASTFM_USERNAME(LastFMUsernameKey, ""),
    LISTEN_TOGETHER_SERVER_URL(ListenTogetherServerUrlKey, ListenTogetherServers.defaultServerUrl),

    /** Empty: the device's own name. */
    CONNECT_DEVICE_NAME(ConnectDeviceNameKey, ""),
    CONNECT_RELAY_URL(ConnectRelayUrlKey, ""),

    /** A SongSortType name: the order of the liked and downloaded songs, as on Android. */
    SONG_SORT_TYPE(SongSortTypeKey, SongSortType.CREATE_DATE.name),

    /** An AudioQuality name (AUTO, HIGH, LOW); streaming may use Opus rewrapped to CAF, downloads and the fallback use MP4, see streamAudioQuality. */
    AUDIO_QUALITY(AudioQualityKey, AudioQuality.AUTO.name),

    /** The same for downloads; iOS only, Android downloads follow AUDIO_QUALITY. */
    DOWNLOAD_AUDIO_QUALITY(DownloadAudioQualityKey, AudioQuality.AUTO.name),
}

enum class IntSetting(internal val key: Preferences.Key<Int>, internal val default: Int) {
    /** In megabytes. */
    MAX_IMAGE_CACHE_SIZE(MaxImageCacheSizeKey, 512),

    /** In megabytes; -1 is no limit. */
    MAX_SONG_CACHE_SIZE(MaxSongCacheSizeKey, 1024),
    SCROBBLE_MIN_SONG_DURATION(ScrobbleMinSongDurationKey, LastFM.DEFAULT_SCROBBLE_MIN_SONG_DURATION),
    SCROBBLE_DELAY_SECONDS(ScrobbleDelaySecondsKey, LastFM.DEFAULT_SCROBBLE_DELAY_SECONDS),
}

enum class FloatSetting(internal val key: Preferences.Key<Float>, internal val default: Float) {
    /** In seconds. */
    CROSSFADE_DURATION(CrossfadeDurationKey, 5f),

    /** In points; the iOS lyric line is a large title, Android's default is 24. */
    LYRICS_TEXT_SIZE(LyricsTextSizeKey, 38f),

    /** iOS only: multiples of the romanization's and the translation's own sizes under the lyrics. */
    LYRICS_ROMANIZATION_SCALE(floatPreferencesKey("lyricsRomanizationScale"), 1f),
    LYRICS_TRANSLATION_SCALE(floatPreferencesKey("lyricsTranslationScale"), 1f),

    /** A multiple of the text's own line height. */
    LYRICS_LINE_SPACING(LyricsLineSpacingKey, 1.3f),

    /** A share of the track, 0 to 1. */
    SCROBBLE_DELAY_PERCENT(ScrobbleDelayPercentKey, LastFM.DEFAULT_SCROBBLE_DELAY_PERCENT),
    DYNAMIC_BACKGROUND_SPEED(DynamicBackgroundSpeedKey, DynamicBackgroundSpeedDefault),
    DYNAMIC_BACKGROUND_WARP(DynamicBackgroundWarpKey, DynamicBackgroundWarpDefault),
    DYNAMIC_BACKGROUND_SATURATION(DynamicBackgroundSaturationKey, DynamicBackgroundSaturationDefault),
    DYNAMIC_BACKGROUND_BRIGHTNESS(DynamicBackgroundBrightnessKey, DynamicBackgroundBrightnessDefault),

    /** Kawase blur passes on the cover texture, 0 to 16. */
    DYNAMIC_BACKGROUND_BLUR(DynamicBackgroundBlurKey, DynamicBackgroundBlurDefault),

    /** How much the background reacts to the beat, 0 to 1. */
    DYNAMIC_BACKGROUND_BEAT_STRENGTH(DynamicBackgroundBeatStrengthKey, DynamicBackgroundBeatStrengthDefault),

    /** In points, as Android's sp; larger than Android's default to match the iOS line. */
    ACCOMPANIST_FONT_SIZE(AccompanistFontSizeKey, 38f),

    /** A multiple of the font size. */
    ACCOMPANIST_LINE_HEIGHT(AccompanistLineHeightKey, AccompanistLineHeightDefault),

    /** In points, as Android's dp. */
    ACCOMPANIST_ITEM_SPACING(AccompanistItemSpacingKey, AccompanistItemSpacingDefault),

    /** Android pixels of blur per line away from the focused one. */
    ACCOMPANIST_BLUR_STRENGTH(AccompanistBlurStrengthKey, AccompanistBlurStrengthDefault),
    ACCOMPANIST_SUNG_LINE_OPACITY(AccompanistSungLineOpacityKey, AccompanistSungLineOpacityDefault),

    /** Where the focused line's top rests, as a share of the view's height. */
    ACCOMPANIST_FOCUS_POSITION(AccompanistFocusPositionKey, AccompanistFocusPositionDefault),

    /** In milliseconds. */
    ACCOMPANIST_SCROLL_DURATION(AccompanistScrollDurationKey, AccompanistScrollDurationDefault),

    /** In seconds; 0 waits for the resync button. */
    ACCOMPANIST_AUTO_RESUME(AccompanistAutoResumeKey, AccompanistAutoResumeDefault),
}

/** The stored settings at one moment. */
class SettingsSnapshot internal constructor(private val preferences: Preferences) {
    fun isOn(setting: BoolSetting): Boolean = preferences[setting.key] ?: setting.default

    fun text(setting: TextSetting): String = preferences[setting.key] ?: setting.default

    fun number(setting: IntSetting): Int = preferences[setting.key] ?: setting.default

    fun decimal(setting: FloatSetting): Float = preferences[setting.key] ?: setting.default
}

// On the main thread, like the callers of the setters, so that the bookkeeping below needs no lock.
private val settingsScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

private var pendingWrites = 0

/** Counts the setter calls, so that a write can tell whether another one came after it. */
private var lastWrite = 0

private val current: MutableStateFlow<Preferences> by lazy {
    val store = PlatformContext.INSTANCE.dataStore
    val stored =
        try {
            runBlocking(ioDispatcher) { store.data.first() }
        } catch (e: Throwable) {
            Logger.w("Could not read the settings", e, "Settings")
            emptyPreferences()
        }
    MutableStateFlow(stored).also { flow ->
        settingsScope.launch {
            store.data.catch { Logger.w("Could not follow the settings", it, "Settings") }.collect {
                // What the store says while a write is on its way is older than what the screen shows.
                if (pendingWrites == 0) flow.value = it
            }
        }
    }
}

/** A setter has already taken effect here when it returns. */
fun currentSettings(): SettingsSnapshot = SettingsSnapshot(current.value)

fun settingsSnapshots(): Flow<SettingsSnapshot> = current.map(::SettingsSnapshot)

private fun <T> store(key: Preferences.Key<T>, value: T) {
    current.value = current.value.toMutablePreferences().apply { this[key] = value }.toPreferences()
    pendingWrites++
    val write = ++lastWrite
    settingsScope.launch {
        PlatformContext.INSTANCE.safeDataStoreEdit { it[key] = value }
        // Also puts back what is really stored when the write failed.
        if (--pendingWrites == 0) {
            runCatching {
                val stored = PlatformContext.INSTANCE.dataStore.data.first()
                // A setter called during the read has shown its value, which this older read lacks.
                if (write == lastWrite) current.value = stored
            }
        }
    }
}

fun setBool(setting: BoolSetting, value: Boolean) = store(setting.key, value)

fun setText(setting: TextSetting, value: String) = store(setting.key, value)

fun setInt(setting: IntSetting, value: Int) = store(setting.key, value)

fun setFloat(setting: FloatSetting, value: Float) = store(setting.key, value)

data class SettingOption(val code: String, val name: String)

/** The stream the current song plays from, such as "AAC 128 kbps", for the audio quality footer; null while none is known. */
fun playingStreamFormat(): Flow<String?> =
    IosPlayerController.currentFormat.map { format ->
        format?.let {
            val codec = if (it.codecs.startsWith("mp4a")) "AAC" else it.codecs.substringBefore('.').uppercase()
            "$codec ${it.bitrate / 1000} kbps"
        }
    }

/** What the content language can be set to, next to [SYSTEM_DEFAULT]. */
fun contentLanguages(): List<SettingOption> = LanguageCodeToName.map { SettingOption(it.key, it.value) }

/** What the content country can be set to, next to [SYSTEM_DEFAULT]. */
fun contentCountries(): List<SettingOption> = CountryCodeToName.map { SettingOption(it.key, it.value) }

/** The value that stands for "follow the device" in the content language and country. */
fun systemDefaultOption(): String = SYSTEM_DEFAULT

/** Removes every played-song event. */
fun clearListenHistory() {
    runCatching { SharedDependencies.database.query { clearListenHistory() } }
        .onFailure { Logger.e(it, "Settings") { "The listening history could not be cleared" } }
}

/** A lyrics provider as Android's priority list shows it. */
data class LyricsProviderOption(val id: String, val name: String)

/** The providers that have a switch; YouTube's two have none and always come last in a search. */
private val lyricsProviderSwitches =
    mapOf(
        "BetterLyrics" to BoolSetting.ENABLE_BETTER_LYRICS,
        "AMLL" to BoolSetting.ENABLE_AMLL,
        "Unison" to BoolSetting.ENABLE_UNISON,
        "LrcLib" to BoolSetting.ENABLE_LRCLIB,
        "KuGou" to BoolSetting.ENABLE_KUGOU,
        "Paxsenix" to BoolSetting.ENABLE_PAXSENIX,
        "LyricsPlus" to BoolSetting.ENABLE_LYRICS_PLUS,
        "Zemer" to BoolSetting.ENABLE_ZEMER,
        "LRCMux" to BoolSetting.ENABLE_LRCMUX,
        "LrcRed" to BoolSetting.ENABLE_LRCRED,
    )

private val lyricsProviderNames = mapOf("BetterLyrics" to "Better Lyrics", "AMLL" to "AMLL TTML DB", "LrcRed" to "lrc.red")

private fun lyricsProviderOrder(): List<String> =
    LyricsProviderRegistry.deserializeProviderOrder(currentSettings().text(TextSetting.LYRICS_PROVIDER_ORDER))

/** The switched-on providers, highest priority first, as Android's priority dialog lists them. */
fun enabledLyricsProviders(): List<LyricsProviderOption> {
    val settings = currentSettings()
    return lyricsProviderOrder()
        .filter { id -> lyricsProviderSwitches[id]?.let(settings::isOn) == true }
        .map { LyricsProviderOption(it, lyricsProviderNames[it] ?: it) }
}

/** Stores [enabledIds] in this order, followed by every other provider in its stored order, as Android does. */
fun setLyricsProviderOrder(enabledIds: List<String>) {
    val rest = lyricsProviderOrder().filter { it !in enabledIds }
    setText(TextSetting.LYRICS_PROVIDER_ORDER, LyricsProviderRegistry.serializeProviderOrder(enabledIds + rest))
}

/** Android's romanization languages, in its order. */
private val romanizeLanguageNames =
    listOf("Japanese", "Korean", "Chinese", "Hindi", "Punjabi", "Russian", "Ukrainian", "Serbian", "Bulgarian", "Belarusian", "Kyrgyz", "Macedonian")

/** The languages iOS can romanize: Android's romanizer has no Punjabi. */
private val iosRomanizeLanguages = romanizeLanguageNames - "Punjabi"

data class RomanizeLanguage(val name: String, val isOn: Boolean)

private fun romanizeStates(stored: String): Map<String, Boolean> {
    val saved = stored.split(",").mapNotNull { entry ->
        entry.split(":").takeIf { it.size == 2 }?.let { (language, on) -> language to on.toBoolean() }
    }.toMap()
    return romanizeLanguageNames.associateWith { saved[it] ?: true }
}

/** The enabled romanization languages that iOS can romanize, from the stored list. */
internal fun SettingsSnapshot.romanizedLanguages(): List<String> =
    romanizeStates(text(TextSetting.LYRICS_ROMANIZE_LIST)).filter { it.value && it.key in iosRomanizeLanguages }.keys.toList()

/** The languages the settings page offers, each on or off in [stored], the romanize list setting. */
fun romanizeLanguages(stored: String): List<RomanizeLanguage> {
    val states = romanizeStates(stored)
    return iosRomanizeLanguages.map { RomanizeLanguage(it, states.getValue(it)) }
}

/** [stored] with [name] switched; every language is written, as Android's page does, so the ones iOS does not offer keep their state. */
fun romanizeListWith(stored: String, name: String, isOn: Boolean): String {
    val states = romanizeStates(stored) + (name to isOn)
    return romanizeLanguageNames.joinToString(",") { "$it:${states.getValue(it)}" }
}

/** Android's AI providers, in its order, with the endpoint each is reached at; Custom keeps the one typed in. */
private val aiEndpoints = linkedMapOf(
    "OpenRouter" to OpenRouterDefaultBaseUrl,
    "OpenAI" to "https://api.openai.com/v1/chat/completions",
    "Perplexity" to "https://api.perplexity.ai/chat/completions",
    "Claude" to "https://api.anthropic.com/v1/messages",
    "Gemini" to "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
    "XAi" to "https://api.x.ai/v1/chat/completions",
    "Mistral" to "https://api.mistral.ai/v1/chat/completions",
    "Inception" to "https://api.inceptionlabs.ai/v1/chat/completions",
    "DeepL" to "https://api.deepl.com/v2/translate",
    "Custom" to "",
)

val aiProviders: List<String> get() = aiEndpoints.keys.toList()

/** Sets the provider and, but for Custom, its endpoint: a key must not go to another provider's URL. */
fun setAiProvider(provider: String) {
    setText(TextSetting.AI_PROVIDER, provider)
    aiEndpoints[provider]?.takeIf { it.isNotEmpty() }?.let { setText(TextSetting.AI_BASE_URL, it) }
}
