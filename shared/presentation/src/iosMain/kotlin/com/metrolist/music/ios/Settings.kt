package com.metrolist.music.ios

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import co.touchlab.kermit.Logger
import com.metrolist.lastfm.LastFM
import com.metrolist.music.constants.AccompanistAdditiveBlendKey
import com.metrolist.music.constants.AccompanistAutoResumeDefault
import com.metrolist.music.constants.AccompanistAutoResumeKey
import com.metrolist.music.constants.AccompanistBlurKey
import com.metrolist.music.constants.AccompanistBlurStrengthDefault
import com.metrolist.music.constants.AccompanistBlurStrengthKey
import com.metrolist.music.constants.AccompanistFocusPositionDefault
import com.metrolist.music.constants.AccompanistFocusPositionKey
import com.metrolist.music.constants.AccompanistFontSizeDefault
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
import com.metrolist.music.constants.EnableBetterLyricsKey
import com.metrolist.music.constants.EnableKugouKey
import com.metrolist.music.constants.EnableLastFMScrobblingKey
import com.metrolist.music.constants.EnableLrcLibKey
import com.metrolist.music.constants.EnableSongCacheKey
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
import com.metrolist.music.constants.ShowDownloadedPlaylistKey
import com.metrolist.music.constants.ShowLikedPlaylistKey
import com.metrolist.music.constants.ShowMonthlyListenersKey
import com.metrolist.music.constants.SimilarContent
import com.metrolist.music.constants.SleepTimerFadeOutKey
import com.metrolist.music.constants.SleepTimerStopAfterCurrentSongKey
import com.metrolist.music.constants.SongSortDescendingKey
import com.metrolist.music.constants.SongSortType
import com.metrolist.music.constants.SongSortTypeKey
import com.metrolist.music.constants.SwipeThumbnailKey
import com.metrolist.music.constants.SwipeToRemoveSongKey
import com.metrolist.music.constants.SwipeToSongKey
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.ioDispatcher
import com.metrolist.music.listentogether.ListenTogetherServers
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
    LYRICS_CLICK(LyricsClickKey, true),
    LYRICS_SCROLL(LyricsScrollKey, true),
    LYRICS_GLOW(LyricsGlowEffectKey, false),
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
    LISTEN_TOGETHER_AUTO_APPROVE_JOINS(ListenTogetherAutoApprovalKey, false),
    LISTEN_TOGETHER_AUTO_APPROVE_SUGGESTIONS(ListenTogetherAutoApproveSuggestionsKey, false),
    LISTEN_TOGETHER_SYNC_VOLUME(ListenTogetherSyncVolumeKey, true),
    CONNECT_ENABLED(ConnectEnabledKey, false),
    CONNECT_RELAY_ENABLED(ConnectRelayEnabledKey, false),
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
    DEFAULT_OPEN_TAB(DefaultOpenTabKey, "HOME"),
    GRID_ITEM_SIZE(GridItemsSizeKey, GridItemSize.BIG.name),
    // Dynamic by default on iOS only.
    PLAYER_BACKGROUND_STYLE(PlayerBackgroundStyleKey, PlayerBackgroundStyle.DYNAMIC.name),
    CONTENT_LANGUAGE(ContentLanguageKey, SYSTEM_DEFAULT),
    CONTENT_COUNTRY(ContentCountryKey, SYSTEM_DEFAULT),
    QUICK_PICKS(QuickPicksKey, QuickPicks.QUICK_PICKS.name),
    ADD_TO_PLAYLIST_POSITION(AddToPlaylistPositionKey, AddToPlaylistPosition.BEGINNING.name),
    // The iOS lyrics are set left, as in Apple Music; Android centres them.
    LYRICS_TEXT_POSITION(LyricsTextPositionKey, "LEFT"),
    LYRICS_ANIMATION_STYLE(LyricsAnimationStyleKey, LyricsAnimationStyle.APPLE.name),
    LISTEN_TOGETHER_USERNAME(ListenTogetherUsernameKey, ""),

    /** Empty when logged out. Written by [lastFmLogin] and [lastFmLogout] together with the session, never by a settings row. */
    LASTFM_USERNAME(LastFMUsernameKey, ""),
    LISTEN_TOGETHER_SERVER_URL(ListenTogetherServerUrlKey, ListenTogetherServers.defaultServerUrl),

    /** Empty: the device's own name. */
    CONNECT_DEVICE_NAME(ConnectDeviceNameKey, ""),
    CONNECT_RELAY_URL(ConnectRelayUrlKey, ""),

    /** A SongSortType name: the order of the liked and downloaded songs, as on Android. */
    SONG_SORT_TYPE(SongSortTypeKey, SongSortType.CREATE_DATE.name),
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
    LYRICS_TEXT_SIZE(LyricsTextSizeKey, 34f),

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

    /** In points, as Android's sp. */
    ACCOMPANIST_FONT_SIZE(AccompanistFontSizeKey, AccompanistFontSizeDefault),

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

/** What the content language can be set to, next to [SYSTEM_DEFAULT]. */
fun contentLanguages(): List<SettingOption> = LanguageCodeToName.map { SettingOption(it.key, it.value) }

/** What the content country can be set to, next to [SYSTEM_DEFAULT]. */
fun contentCountries(): List<SettingOption> = CountryCodeToName.map { SettingOption(it.key, it.value) }

/** The value that stands for "follow the device" in the content language and country. */
fun systemDefaultOption(): String = SYSTEM_DEFAULT

/** Removes every played-song event, in sample mode too: the listening history is the library's own. */
fun clearListenHistory() {
    runCatching { SharedDependencies.database.query { clearListenHistory() } }
        .onFailure { Logger.e(it, "Settings") { "The listening history could not be cleared" } }
}
