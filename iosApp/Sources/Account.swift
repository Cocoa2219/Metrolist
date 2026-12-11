import Shared
import SwiftUI
import UIKit
import WebKit

/// The account sheet: the profile with sign in / out on top, then every settings category.
struct AccountView: View {
    @Environment(AppModel.self) private var app: AppModel
    @Environment(\.dismiss) private var dismiss: DismissAction
    @AppStorage(SettingsKey.darkTheme) private var darkTheme: String = "system"
    @State private var showLogin: Bool = false
    @State private var confirmLogout: Bool = false

    var body: some View {
        NavigationStack {
            List {
                profileSection
                SettingsSections()
                sampleSection
            }
            .environment(\.defaultMinListRowHeight, SettingsMetrics.rowHeight)
            .navigationTitle("account")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button {
                        dismiss()
                    } label: {
                        Image(systemName: "xmark")
                    }
                    .accessibilityLabel(Text("close"))
                }
            }
        }
        .tint(Theme.accent)
        // The window override alone does not restyle a sheet that is already up.
        .preferredColorScheme(darkTheme == "on" ? ColorScheme.dark : (darkTheme == "off" ? ColorScheme.light : nil))
        .sheet(isPresented: $showLogin) {
            LoginView { name in
                app.account = name
            }
        }
        .alert(Text("action_logout"), isPresented: $confirmLogout) {
            Button("action_logout", role: .destructive) {
                logOut()
            }
            Button("cancel", role: .cancel) {}
        } message: {
            Text(verbatim: "Your library and recommendations will no longer be shown on this device.")
        }
        .onAppear {
            SettingsAppearance.apply(darkTheme)
        }
    }

    /// Avatar, name and the sign in / out button, centred on the sheet's own background.
    private var profileSection: some View {
        Section {
            VStack(spacing: 6) {
                AccountAvatar(size: SettingsMetrics.profileAvatar)
                    .padding(.bottom, 6)
                if let name: String = app.account {
                    Text(verbatim: name)
                        .font(Font.title2.bold())
                        .lineLimit(1)
                    Text(verbatim: "YouTube Music")
                        .font(Font.subheadline)
                        .foregroundStyle(.secondary)
                    Button("action_logout", role: .destructive) {
                        confirmLogout = true
                    }
                    .buttonStyle(.bordered)
                    .buttonBorderShape(.capsule)
                    .padding(.top, 10)
                } else {
                    Text(verbatim: "YouTube Music")
                        .font(Font.title2.bold())
                    Text(verbatim: "Log in to see your library and recommendations.")
                        .font(Font.subheadline)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                    Button {
                        showLogin = true
                    } label: {
                        Text("action_login")
                            .font(Font.headline)
                            .padding(.horizontal, 28)
                            .padding(.vertical, 4)
                    }
                    .buttonStyle(.borderedProminent)
                    .buttonBorderShape(.capsule)
                    .padding(.top, 10)
                }
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 4)
            .listRowBackground(Color.clear)
            .listRowInsets(EdgeInsets())
        }
    }

    private var sampleSection: some View {
        Section {
            Toggle(isOn: sampleMode) {
                Label {
                    Text(verbatim: "Sample data")
                } icon: {
                    Image(systemName: "shippingbox")
                }
            }
        } footer: {
            Text(verbatim: "Shows a built-in catalogue and plays 30-second previews. Turn off to use YouTube Music.")
        }
    }

    private var sampleMode: Binding<Bool> {
        Binding<Bool>(
            get: { app.sampleMode },
            set: { app.setSampleMode($0) }
        )
    }

    private func logOut() {
        Task {
            try? await SessionKt.logout()
            // Otherwise the web view would sign straight back in.
            await WKWebsiteDataStore.default().removeData(
                ofTypes: WKWebsiteDataStore.allWebsiteDataTypes(),
                modifiedSince: .distantPast
            )
            app.account = nil
        }
    }
}

// MARK: - Shared pieces

private enum SettingsMetrics {
    /// 52 pt rows.
    static let rowHeight: CGFloat = 52
    static let profileAvatar: CGFloat = 76
}

/// UserDefaults keys read by more than one view.
private enum SettingsKey {
    static let darkTheme: String = "settings.darkTheme"
}

@MainActor
private enum SettingsAppearance {
    /// `value` is "system", "on" or "off". SwiftUI's preferredColorScheme would only reach the sheet,
    /// so the windows are overridden instead.
    static func apply(_ value: String) {
        let style: UIUserInterfaceStyle
        if value == "on" {
            style = UIUserInterfaceStyle.dark
        } else if value == "off" {
            style = UIUserInterfaceStyle.light
        } else {
            style = UIUserInterfaceStyle.unspecified
        }
        for scene: UIScene in UIApplication.shared.connectedScenes {
            guard let windowScene: UIWindowScene = scene as? UIWindowScene else { continue }
            for window: UIWindow in windowScene.windows {
                window.overrideUserInterfaceStyle = style
            }
        }
    }
}

private struct SettingsToggle: View {
    let title: LocalizedStringKey
    let detail: LocalizedStringKey?
    @Binding var isOn: Bool

    init(_ title: LocalizedStringKey, detail: LocalizedStringKey? = nil, isOn: Binding<Bool>) {
        self.title = title
        self.detail = detail
        self._isOn = isOn
    }

    var body: some View {
        Toggle(isOn: $isOn) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                if let detail: LocalizedStringKey = detail {
                    Text(detail)
                        .font(Theme.Fonts.footnote)
                        .foregroundStyle(.secondary)
                }
            }
        }
    }
}

private struct SettingsLink<Destination: View>: View {
    let title: LocalizedStringKey
    let systemImage: String
    let destination: () -> Destination

    init(_ title: LocalizedStringKey, systemImage: String, @ViewBuilder destination: @escaping () -> Destination) {
        self.title = title
        self.systemImage = systemImage
        self.destination = destination
    }

    var body: some View {
        NavigationLink {
            destination()
        } label: {
            Label(title, systemImage: systemImage)
        }
    }
}

/// A stepper row with its value shown at the trailing edge.
private struct SettingsStepper: View {
    let title: LocalizedStringKey
    let suffix: String
    let range: ClosedRange<Int>
    let step: Int
    @Binding var value: Int

    var body: some View {
        Stepper(value: $value, in: range, step: step) {
            HStack {
                Text(title)
                Spacer(minLength: 8)
                Text(verbatim: "\(value)\(suffix)")
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
            }
        }
    }
}

/// A destructive row that asks before acting and shows a checkmark once done.
private struct SettingsClearButton: View {
    let title: LocalizedStringKey
    let question: LocalizedStringKey
    let action: () -> Void

    @State private var asking: Bool = false
    @State private var done: Bool = false

    var body: some View {
        Button(role: .destructive) {
            asking = true
        } label: {
            HStack {
                Text(title)
                Spacer(minLength: 8)
                if done {
                    Image(systemName: "checkmark")
                        .foregroundStyle(.secondary)
                }
            }
        }
        .confirmationDialog(Text(question), isPresented: $asking, titleVisibility: .visible) {
            Button("clear", role: .destructive) {
                action()
                done = true
            }
            Button("cancel", role: .cancel) {}
        }
    }
}

// MARK: - Settings root

/// Every settings category, as sections of the account sheet's list.
private struct SettingsSections: View {
    var body: some View {
        Group {
            Section {
                SettingsLink("appearance", systemImage: "paintpalette") {
                    AppearanceSettingsPage()
                }
            } header: {
                Text("settings_section_ui")
            }
            Section {
                SettingsLink("player_and_audio", systemImage: "speaker.wave.2") {
                    PlayerSettingsPage()
                }
                SettingsLink("content", systemImage: "globe") {
                    ContentSettingsPage()
                }
                SettingsLink("lyrics", systemImage: "quote.bubble") {
                    LyricsSettingsPage()
                }
            } header: {
                Text("settings_section_player_content")
            }
            Section {
                SettingsLink("privacy", systemImage: "hand.raised") {
                    PrivacySettingsPage()
                }
            } header: {
                Text("settings_section_privacy")
            }
            Section {
                SettingsLink("storage", systemImage: "internaldrive") {
                    StorageSettingsPage()
                }
            } header: {
                Text("settings_section_storage")
            }
            Section {
                SettingsLink("lastfm_integration", systemImage: "music.note.list") {
                    LastFMSettingsPage()
                }
                SettingsLink("listen_together", systemImage: "person.2") {
                    ListenTogetherSettingsPage()
                }
            } header: {
                Text("integrations")
            }
            Section {
                SettingsLink("about", systemImage: "info.circle") {
                    AboutSettingsPage()
                }
            } header: {
                Text("settings_section_system")
            } footer: {
                Text(verbatim: "In this preview, settings are saved on this device. Dark theme, autoplay and the clear actions take effect; the others do not change the app yet.")
            }
        }
    }
}

// MARK: - Appearance

private struct AppearanceSettingsPage: View {
    @AppStorage(SettingsKey.darkTheme) private var darkTheme: String = "system"
    @AppStorage("settings.pureBlack") private var pureBlack: Bool = false
    @AppStorage("settings.playerBackground") private var playerBackground: String = "gradient"
    @AppStorage("settings.sliderStyle") private var sliderStyle: String = "default"
    @AppStorage("settings.hidePlayerThumbnail") private var hidePlayerThumbnail: Bool = false
    @AppStorage("settings.swipeThumbnail") private var swipeThumbnail: Bool = true
    @AppStorage("settings.defaultOpenTab") private var defaultOpenTab: String = "home"
    @AppStorage("settings.gridCellSize") private var gridCellSize: String = "big"
    @AppStorage("settings.swipeSongToAdd") private var swipeSongToAdd: Bool = false
    @AppStorage("settings.swipeSongToRemove") private var swipeSongToRemove: Bool = false
    @AppStorage("settings.showLikedPlaylist") private var showLikedPlaylist: Bool = true
    @AppStorage("settings.showDownloadedPlaylist") private var showDownloadedPlaylist: Bool = true

    var body: some View {
        Form {
            themeSection
            playerSection
            miscSection
            playlistsSection
        }
        .navigationTitle("appearance")
        .navigationBarTitleDisplayMode(.inline)
        .onChange(of: darkTheme) { _, value in
            SettingsAppearance.apply(value)
        }
    }

    private var themeSection: some View {
        Section {
            Picker("dark_theme", selection: $darkTheme) {
                Text("dark_theme_follow_system").tag("system")
                Text("dark_theme_on").tag("on")
                Text("dark_theme_off").tag("off")
            }
            SettingsToggle("pure_black", isOn: $pureBlack)
        } header: {
            Text("theme")
        }
    }

    private var playerSection: some View {
        Section {
            Picker("player_background_style", selection: $playerBackground) {
                Text("follow_theme").tag("theme")
                Text("gradient").tag("gradient")
                Text("player_background_blur").tag("blur")
            }
            Picker("player_slider_style", selection: $sliderStyle) {
                Text("default_").tag("default")
                Text("wavy").tag("wavy")
                Text("slim").tag("slim")
                Text("squiggly").tag("squiggly")
            }
            SettingsToggle("hide_player_thumbnail", detail: "hide_player_thumbnail_desc", isOn: $hidePlayerThumbnail)
            SettingsToggle("enable_swipe_thumbnail", isOn: $swipeThumbnail)
        } header: {
            Text("player")
        }
    }

    private var miscSection: some View {
        Section {
            Picker("default_open_tab", selection: $defaultOpenTab) {
                Text("home").tag("home")
                Text("search").tag("search")
                Text("filter_library").tag("library")
            }
            Picker("grid_cell_size", selection: $gridCellSize) {
                Text("big").tag("big")
                Text("small").tag("small")
            }
            SettingsToggle("swipe_song_to_add", isOn: $swipeSongToAdd)
            SettingsToggle("swipe_song_to_remove", isOn: $swipeSongToRemove)
        } header: {
            Text("misc")
        }
    }

    private var playlistsSection: some View {
        Section {
            SettingsToggle("show_liked_playlist", isOn: $showLikedPlaylist)
            SettingsToggle("show_downloaded_playlist", isOn: $showDownloadedPlaylist)
        } header: {
            Text("auto_playlists")
        }
    }
}

// MARK: - Player and audio

private struct PlayerSettingsPage: View {
    @Environment(PlayerModel.self) private var player: PlayerModel
    @AppStorage("settings.audioQuality") private var audioQuality: String = "auto"
    @AppStorage("settings.crossfade") private var crossfade: Bool = false
    @AppStorage("settings.crossfadeSeconds") private var crossfadeSeconds: Double = 5
    @AppStorage("settings.skipSilence") private var skipSilence: Bool = false
    @AppStorage("settings.audioNormalization") private var audioNormalization: Bool = true
    @AppStorage("settings.progressiveSeek") private var progressiveSeek: Bool = true
    @AppStorage("settings.persistentQueue") private var persistentQueue: Bool = true
    @AppStorage("settings.autoLoadMore") private var autoLoadMore: Bool = true
    @AppStorage("settings.similarContent") private var similarContent: Bool = true
    @AppStorage("settings.rememberShuffleRepeat") private var rememberShuffleRepeat: Bool = true
    @AppStorage("settings.autoSkipOnError") private var autoSkipOnError: Bool = true
    @AppStorage("settings.keepScreenOn") private var keepScreenOn: Bool = false

    var body: some View {
        Form {
            audioSection
            queueSection
            miscSection
        }
        .navigationTitle("player_and_audio")
        .navigationBarTitleDisplayMode(.inline)
    }

    private var audioSection: some View {
        Section {
            Picker("audio_quality", selection: $audioQuality) {
                Text("audio_quality_auto").tag("auto")
                Text("audio_quality_high").tag("high")
                Text("audio_quality_low").tag("low")
            }
            SettingsToggle("crossfade", detail: "crossfade_desc", isOn: $crossfade)
            if crossfade {
                crossfadeRow
            }
            SettingsToggle("skip_silence", detail: "skip_silence_desc", isOn: $skipSilence)
            SettingsToggle("audio_normalization", isOn: $audioNormalization)
            SettingsToggle("seek_seconds_addup", detail: "seek_seconds_addup_description", isOn: $progressiveSeek)
        } header: {
            Text("player")
        }
    }

    private var crossfadeRow: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text("crossfade_duration")
                Spacer(minLength: 8)
                Text(verbatim: "\(Int(crossfadeSeconds)) s")
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
            }
            Slider(value: $crossfadeSeconds, in: 1...10, step: 1)
        }
    }

    private var queueSection: some View {
        Section {
            SettingsToggle("persistent_queue", detail: "persistent_queue_desc", isOn: $persistentQueue)
            SettingsToggle("auto_load_more", detail: "auto_load_more_desc", isOn: $autoLoadMore)
            SettingsToggle("autoplay", detail: "autoplay_desc", isOn: autoplay)
            SettingsToggle("enable_similar_content", detail: "similar_content_desc", isOn: $similarContent)
            SettingsToggle(
                "remember_shuffle_and_repeat",
                detail: "remember_shuffle_and_repeat_desc",
                isOn: $rememberShuffleRepeat
            )
            SettingsToggle("auto_skip_next_on_error", detail: "auto_skip_next_on_error_desc", isOn: $autoSkipOnError)
        } header: {
            Text("queue")
        }
    }

    private var miscSection: some View {
        Section {
            SettingsToggle("keep_screen_on_when_player_is_expanded", isOn: $keepScreenOn)
        } header: {
            Text("misc")
        }
    }

    /// The player's own autoplay switch, the same one the queue shows.
    private var autoplay: Binding<Bool> {
        Binding<Bool>(
            get: { player.autoplay },
            set: { enabled in
                if enabled != player.autoplay {
                    player.toggleAutoplay()
                }
            }
        )
    }
}

// MARK: - Content

private struct SettingsOption {
    let code: String
    let name: String
}

private struct ContentSettingsPage: View {
    @AppStorage("settings.contentLanguage") private var contentLanguage: String = "system"
    @AppStorage("settings.contentCountry") private var contentCountry: String = "system"
    @AppStorage("settings.hideExplicit") private var hideExplicit: Bool = false
    @AppStorage("settings.hideVideoSongs") private var hideVideoSongs: Bool = false
    @AppStorage("settings.hideShorts") private var hideShorts: Bool = true
    @AppStorage("settings.quickPicks") private var quickPicks: String = "quick_picks"
    @AppStorage("settings.topLength") private var topLength: Int = 50
    @AppStorage("settings.randomizeHome") private var randomizeHome: Bool = false
    @AppStorage("settings.addToPlaylistPosition") private var addToPlaylistPosition: String = "end"
    @AppStorage("settings.showArtistDescription") private var showArtistDescription: Bool = true
    @AppStorage("settings.showArtistSubscribers") private var showArtistSubscribers: Bool = true
    @AppStorage("settings.showArtistListeners") private var showArtistListeners: Bool = true

    private static let languages: [SettingsOption] = [
        SettingsOption(code: "en", name: "English"),
        SettingsOption(code: "de", name: "Deutsch"),
        SettingsOption(code: "es", name: "Español"),
        SettingsOption(code: "fr", name: "Français"),
        SettingsOption(code: "it", name: "Italiano"),
        SettingsOption(code: "ja", name: "日本語"),
        SettingsOption(code: "ko", name: "한국어"),
        SettingsOption(code: "pt", name: "Português"),
        SettingsOption(code: "ru", name: "Русский"),
        SettingsOption(code: "zh", name: "中文")
    ]

    private static let countries: [SettingsOption] = [
        SettingsOption(code: "US", name: "United States"),
        SettingsOption(code: "GB", name: "United Kingdom"),
        SettingsOption(code: "DE", name: "Germany"),
        SettingsOption(code: "FR", name: "France"),
        SettingsOption(code: "ES", name: "Spain"),
        SettingsOption(code: "IT", name: "Italy"),
        SettingsOption(code: "BR", name: "Brazil"),
        SettingsOption(code: "IN", name: "India"),
        SettingsOption(code: "JP", name: "Japan"),
        SettingsOption(code: "KR", name: "South Korea")
    ]

    var body: some View {
        Form {
            generalSection
            homeSection
            playlistsSection
            artistSection
        }
        .navigationTitle("content")
        .navigationBarTitleDisplayMode(.inline)
    }

    private var generalSection: some View {
        Section {
            Picker("content_language", selection: $contentLanguage) {
                Text("system_default").tag("system")
                ForEach(ContentSettingsPage.languages, id: \.code) { language in
                    Text(verbatim: language.name).tag(language.code)
                }
            }
            Picker("content_country", selection: $contentCountry) {
                Text("system_default").tag("system")
                ForEach(ContentSettingsPage.countries, id: \.code) { country in
                    Text(verbatim: country.name).tag(country.code)
                }
            }
            SettingsToggle("hide_explicit", isOn: $hideExplicit)
            SettingsToggle("hide_video_songs", isOn: $hideVideoSongs)
            SettingsToggle("hide_youtube_shorts", isOn: $hideShorts)
        } header: {
            Text("general")
        }
    }

    private var homeSection: some View {
        Section {
            Picker("set_quick_picks", selection: $quickPicks) {
                Text("quick_picks").tag("quick_picks")
                Text("last_song_listened").tag("last_listened")
            }
            SettingsStepper(title: "top_length", suffix: "", range: 10...100, step: 10, value: $topLength)
            SettingsToggle("randomize_home_order", detail: "randomize_home_order_desc", isOn: $randomizeHome)
        } header: {
            Text("home")
        }
    }

    private var playlistsSection: some View {
        Section {
            Picker("add_to_playlist_position", selection: $addToPlaylistPosition) {
                Text("playlist_position_beginning").tag("beginning")
                Text("playlist_position_end").tag("end")
            }
        } header: {
            Text("playlists")
        }
    }

    private var artistSection: some View {
        Section {
            SettingsToggle("show_artist_description", isOn: $showArtistDescription)
            SettingsToggle("show_artist_subscriber_count", isOn: $showArtistSubscribers)
            SettingsToggle("show_artist_monthly_listeners", isOn: $showArtistListeners)
        } header: {
            Text("artist_page_settings")
        }
    }
}

// MARK: - Lyrics

private struct LyricsSettingsPage: View {
    @AppStorage("settings.lyrics.lrclib") private var lrclib: Bool = true
    @AppStorage("settings.lyrics.kugou") private var kugou: Bool = true
    @AppStorage("settings.lyrics.betterLyrics") private var betterLyrics: Bool = true
    @AppStorage("settings.lyrics.position") private var position: String = "left"
    @AppStorage("settings.lyrics.animation") private var animation: String = "apple"
    @AppStorage("settings.lyrics.textSize") private var textSize: Int = 34
    @AppStorage("settings.lyrics.lineSpacing") private var lineSpacing: Int = 6
    @AppStorage("settings.lyrics.tapToSeek") private var tapToSeek: Bool = true
    @AppStorage("settings.lyrics.autoScroll") private var autoScroll: Bool = true
    @AppStorage("settings.lyrics.glow") private var glow: Bool = false
    @AppStorage("settings.lyrics.romanizeAsMain") private var romanizeAsMain: Bool = false
    @AppStorage("settings.lyrics.furigana") private var furigana: Bool = false

    var body: some View {
        Form {
            providerSection
            appearanceSection
            romanizationSection
        }
        .navigationTitle("lyrics")
        .navigationBarTitleDisplayMode(.inline)
    }

    private var providerSection: some View {
        Section {
            SettingsToggle("enable_lrclib", detail: "enable_lrclib_desc", isOn: $lrclib)
            SettingsToggle("enable_kugou", detail: "enable_kugou_desc", isOn: $kugou)
            SettingsToggle("enable_better_lyrics", detail: "enable_better_lyrics_desc", isOn: $betterLyrics)
        } header: {
            Text("lyrics_provider_selection")
        }
    }

    private var appearanceSection: some View {
        Section {
            Picker("lyrics_text_position", selection: $position) {
                Text("left").tag("left")
                Text("center").tag("center")
                Text("right").tag("right")
            }
            Picker("lyrics_animation_style_title", selection: $animation) {
                Text("lyrics_animation_none").tag("none")
                Text("lyrics_animation_fade").tag("fade")
                Text("lyrics_animation_glow").tag("glow")
                Text("lyrics_animation_slide").tag("slide")
                Text("lyrics_animation_karaoke").tag("karaoke")
                Text("lyrics_animation_apple").tag("apple")
            }
            SettingsStepper(title: "lyrics_text_size", suffix: " pt", range: 20...44, step: 2, value: $textSize)
            SettingsStepper(title: "lyrics_line_spacing", suffix: " pt", range: 0...20, step: 2, value: $lineSpacing)
            SettingsToggle("lyrics_click_change", isOn: $tapToSeek)
            SettingsToggle("lyrics_auto_scroll", isOn: $autoScroll)
            SettingsToggle("lyrics_glow_effect", detail: "lyrics_glow_effect_desc", isOn: $glow)
        } header: {
            Text("appearance")
        }
    }

    private var romanizationSection: some View {
        Section {
            SettingsToggle("lyrics_romanize_as_main", isOn: $romanizeAsMain)
            SettingsToggle("lyrics_furigana", detail: "lyrics_furigana_desc", isOn: $furigana)
        } header: {
            Text("lyrics_romanize_title")
        }
    }
}

// MARK: - Privacy

private struct PrivacySettingsPage: View {
    @AppStorage("settings.pauseListenHistory") private var pauseListenHistory: Bool = false
    @AppStorage("settings.pauseSearchHistory") private var pauseSearchHistory: Bool = false
    @AppStorage("settings.disableScreenshot") private var disableScreenshot: Bool = false

    var body: some View {
        Form {
            Section {
                SettingsToggle("pause_listen_history", isOn: $pauseListenHistory)
                SettingsClearButton(
                    title: "clear_listen_history",
                    question: "clear_listen_history_confirm",
                    action: {}
                )
            } header: {
                Text("listen_history")
            }
            Section {
                SettingsToggle("pause_search_history", isOn: $pauseSearchHistory)
                SettingsClearButton(
                    title: "clear_search_history",
                    question: "clear_search_history_confirm",
                    action: { BrowseKt.clearRecentSearches() }
                )
            } header: {
                Text("search_history")
            }
            Section {
                SettingsToggle("disable_screenshot", detail: "disable_screenshot_desc", isOn: $disableScreenshot)
            } header: {
                Text("misc")
            }
        }
        .navigationTitle("privacy")
        .navigationBarTitleDisplayMode(.inline)
    }
}

// MARK: - Storage

private struct StorageSettingsPage: View {
    @Environment(AppModel.self) private var app: AppModel
    // Stand-in figures for the sample catalogue; nothing is downloaded or cached as audio yet.
    @AppStorage("settings.sample.downloadsMB") private var sampleDownloadsMB: Int = 412
    @AppStorage("settings.sample.songCacheMB") private var sampleSongCacheMB: Int = 268
    @AppStorage("settings.songCacheEnabled") private var songCacheEnabled: Bool = true
    @AppStorage("settings.maxSongCacheMB") private var maxSongCacheMB: Int = 1024
    @AppStorage("settings.maxImageCacheMB") private var maxImageCacheMB: Int = 512
    @State private var imageCacheBytes: Int = StorageSettingsPage.imageCacheUsage()

    var body: some View {
        Form {
            downloadsSection
            songCacheSection
            imageCacheSection
        }
        .navigationTitle("storage")
        .navigationBarTitleDisplayMode(.inline)
    }

    private var downloadsSection: some View {
        Section {
            usageRow(megabytes(app.sampleMode ? sampleDownloadsMB : 0))
            SettingsClearButton(
                title: "clear_all_downloads",
                question: "clear_downloads_dialog",
                action: { sampleDownloadsMB = 0 }
            )
        } header: {
            Text("downloaded_songs")
        }
    }

    private var songCacheSection: some View {
        Section {
            SettingsToggle("enable_song_cache", detail: "enable_song_cache_desc", isOn: $songCacheEnabled)
            Picker("max_song_cache_size", selection: $maxSongCacheMB) {
                Text(verbatim: "512 MB").tag(512)
                Text(verbatim: "1 GB").tag(1024)
                Text(verbatim: "2 GB").tag(2048)
                Text(verbatim: "4 GB").tag(4096)
                Text("unlimited").tag(-1)
            }
            .disabled(!songCacheEnabled)
            usageRow(megabytes(app.sampleMode ? sampleSongCacheMB : 0))
            SettingsClearButton(
                title: "clear_song_cache",
                question: "clear_song_cache_dialog",
                action: { sampleSongCacheMB = 0 }
            )
        } header: {
            Text("song_cache")
        }
    }

    private var imageCacheSection: some View {
        Section {
            Picker("max_image_cache_size", selection: $maxImageCacheMB) {
                Text(verbatim: "128 MB").tag(128)
                Text(verbatim: "256 MB").tag(256)
                Text(verbatim: "512 MB").tag(512)
                Text(verbatim: "1 GB").tag(1024)
            }
            usageRow(ByteCountFormatter.string(fromByteCount: Int64(imageCacheBytes), countStyle: .file))
            SettingsClearButton(
                title: "clear_image_cache",
                question: "clear_image_cache_dialog",
                action: {
                    URLCache.shared.removeAllCachedResponses()
                    imageCacheBytes = 0
                }
            )
        } header: {
            Text("image_cache")
        }
    }

    private func usageRow(_ size: String) -> some View {
        Text(verbatim: String(format: String(localized: "size_used"), size))
            .foregroundStyle(.secondary)
    }

    private func megabytes(_ value: Int) -> String {
        ByteCountFormatter.string(fromByteCount: Int64(value) * 1_000_000, countStyle: .file)
    }

    /// Artwork is loaded through the shared URL cache.
    private nonisolated static func imageCacheUsage() -> Int {
        URLCache.shared.currentDiskUsage + URLCache.shared.currentMemoryUsage
    }
}

// MARK: - Last.fm

private struct LastFMSettingsPage: View {
    @AppStorage("settings.lastfm.username") private var username: String = ""
    @AppStorage("settings.lastfm.scrobbling") private var scrobbling: Bool = true
    @AppStorage("settings.lastfm.nowPlaying") private var nowPlaying: Bool = true
    @AppStorage("settings.lastfm.sendLikes") private var sendLikes: Bool = false
    @AppStorage("settings.lastfm.minDuration") private var minDuration: Int = 30
    @AppStorage("settings.lastfm.delayPercent") private var delayPercent: Int = 50
    @AppStorage("settings.lastfm.delayMinutes") private var delayMinutes: Int = 4
    @State private var showLogin: Bool = false

    var body: some View {
        Form {
            accountSection
            optionsSection
            scrobblingSection
        }
        .navigationTitle("lastfm_integration")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: $showLogin) {
            LastFMLoginSheet { name in
                username = name
            }
        }
    }

    private var accountSection: some View {
        Section {
            if username.isEmpty {
                Text("not_logged_in").foregroundStyle(.secondary)
                Button("action_login") {
                    showLogin = true
                }
            } else {
                Label {
                    Text(verbatim: username)
                } icon: {
                    Image(systemName: "person.crop.circle.fill")
                }
                Button("action_logout", role: .destructive) {
                    username = ""
                }
            }
        } header: {
            Text("account")
        } footer: {
            Text(verbatim: "Last.fm is not connected in this preview: logging in only stores the username on this device.")
        }
    }

    private var optionsSection: some View {
        Section {
            SettingsToggle("enable_scrobbling", isOn: $scrobbling)
            SettingsToggle("lastfm_now_playing", isOn: $nowPlaying)
            SettingsToggle("last_fm_send_likes", detail: "last_fm_send_likes_description", isOn: $sendLikes)
        } header: {
            Text("options")
        }
        .disabled(username.isEmpty)
    }

    private var scrobblingSection: some View {
        Section {
            SettingsStepper(
                title: "scrobble_min_track_duration",
                suffix: "",
                range: 10...120,
                step: 10,
                value: $minDuration
            )
            SettingsStepper(
                title: "scrobble_delay_percent",
                suffix: "%",
                range: 30...90,
                step: 10,
                value: $delayPercent
            )
            SettingsStepper(
                title: "scrobble_delay_minutes",
                suffix: "",
                range: 1...8,
                step: 1,
                value: $delayMinutes
            )
        } header: {
            Text("scrobbling_configuration")
        }
        .disabled(username.isEmpty || !scrobbling)
    }
}

private struct LastFMLoginSheet: View {
    let onLogin: (String) -> Void

    @Environment(\.dismiss) private var dismiss: DismissAction
    @State private var username: String = ""
    @State private var password: String = ""

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("username", text: $username)
                        .textContentType(.username)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    SecureField("password", text: $password)
                        .textContentType(.password)
                }
                Section {
                    Button("login") {
                        onLogin(trimmedName)
                        dismiss()
                    }
                    .disabled(trimmedName.isEmpty || password.isEmpty)
                }
            }
            .navigationTitle("lastfm_integration")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button {
                        dismiss()
                    } label: {
                        Image(systemName: "xmark")
                    }
                    .accessibilityLabel(Text("cancel"))
                }
            }
        }
        .presentationDetents([.medium, .large])
    }

    private var trimmedName: String {
        username.trimmingCharacters(in: .whitespacesAndNewlines)
    }
}

// MARK: - Listen Together

private struct ListenTogetherSettingsPage: View {
    @AppStorage("settings.listenTogether.username") private var username: String = ""
    @AppStorage("settings.listenTogether.roomCode") private var roomCode: String = ""
    @AppStorage("settings.listenTogether.isHost") private var isHost: Bool = false
    @AppStorage("settings.listenTogether.serverURL") private var serverURL: String = ""
    @AppStorage("settings.listenTogether.autoApproveJoins") private var autoApproveJoins: Bool = false
    @AppStorage("settings.listenTogether.autoApproveSuggestions") private var autoApproveSuggestions: Bool = false
    @AppStorage("settings.listenTogether.syncVolume") private var syncVolume: Bool = true
    @State private var showJoin: Bool = false
    @State private var joinCode: String = ""

    var body: some View {
        Form {
            usernameSection
            if roomCode.isEmpty {
                lobbySection
            } else {
                roomSection
            }
            optionsSection
        }
        .navigationTitle("listen_together")
        .navigationBarTitleDisplayMode(.inline)
        .alert(Text("listen_together_join_room"), isPresented: $showJoin) {
            TextField("listen_together_room_code", text: $joinCode)
                .textInputAutocapitalization(.characters)
                .autocorrectionDisabled()
            Button("join") {
                join()
            }
            Button("cancel", role: .cancel) {
                joinCode = ""
            }
        }
    }

    private var usernameSection: some View {
        Section {
            TextField("listen_together_username", text: $username)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .disabled(!roomCode.isEmpty)
        } header: {
            Text("listen_together_username")
        }
    }

    private var lobbySection: some View {
        Section {
            Button("listen_together_create_room") {
                roomCode = ListenTogetherSettingsPage.newRoomCode()
                isHost = true
            }
            Button("listen_together_join_room") {
                showJoin = true
            }
        } footer: {
            Text("listen_together_create_room_desc")
        }
        .disabled(trimmedName.isEmpty)
    }

    private var roomSection: some View {
        Section {
            HStack {
                Text("listen_together_room_code")
                Spacer(minLength: 8)
                Text(verbatim: roomCode)
                    .font(Theme.Fonts.headline.monospaced())
                    .textSelection(.enabled)
            }
            ShareLink(item: roomCode) {
                Label("share", systemImage: "square.and.arrow.up")
            }
            Button("leave_room", role: .destructive) {
                roomCode = ""
                isHost = false
            }
        } header: {
            Text(roleTitle)
        } footer: {
            Text(verbatim: "Rooms are simulated in this preview; nobody else can join yet.")
        }
    }

    private var optionsSection: some View {
        Section {
            TextField("listen_together_server_url", text: $serverURL)
                .keyboardType(.URL)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
            SettingsToggle(
                "listen_together_auto_approval_joins",
                detail: "listen_together_auto_approval_joins_desc",
                isOn: $autoApproveJoins
            )
            SettingsToggle(
                "listen_together_auto_approval_suggestions",
                detail: "listen_together_auto_approval_suggestions_desc",
                isOn: $autoApproveSuggestions
            )
            SettingsToggle(
                "listen_together_sync_volume",
                detail: "listen_together_sync_volume_desc",
                isOn: $syncVolume
            )
        } header: {
            Text("settings")
        }
    }

    private var roleTitle: LocalizedStringKey {
        if isHost {
            return "listen_together_you_are_host"
        }
        return "listen_together_you_are_guest"
    }

    private var trimmedName: String {
        username.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private func join() {
        let code: String = joinCode.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        joinCode = ""
        guard !code.isEmpty else { return }
        roomCode = code
        isHost = false
    }

    private static func newRoomCode() -> String {
        let alphabet: [Character] = Array("ABCDEFGHJKLMNPQRSTUVWXYZ23456789")
        var code: String = ""
        for _ in 0..<6 {
            code.append(alphabet[Int.random(in: 0..<alphabet.count)])
        }
        return code
    }
}

// MARK: - About

private struct AboutSettingsPage: View {
    var body: some View {
        Form {
            Section {
                HStack {
                    Text("app_version")
                    Spacer(minLength: 8)
                    Text(verbatim: AboutSettingsPage.version)
                        .foregroundStyle(.secondary)
                }
            } header: {
                Text(verbatim: "Metrolist")
            }
            Section {
                link("credits_view_repo", systemImage: "chevron.left.forwardslash.chevron.right",
                     url: "https://github.com/MetrolistGroup/Metrolist")
                link("credits_discord", systemImage: "bubble.left.and.bubble.right",
                     url: "https://discord.com/invite/zrdbeRG2Mt")
                link("credits_telegram", systemImage: "paperplane",
                     url: "https://t.me/metrolistapp")
            } header: {
                Text("community_and_info")
            }
            Section {
                link("credits_license_name", systemImage: "doc.text",
                     url: "https://github.com/MetrolistGroup/Metrolist/blob/main/LICENSE")
            } footer: {
                Text("credits_license_desc")
            }
        }
        .navigationTitle("about")
        .navigationBarTitleDisplayMode(.inline)
    }

    @ViewBuilder
    private func link(_ title: LocalizedStringKey, systemImage: String, url: String) -> some View {
        if let destination: URL = URL(string: url) {
            Link(destination: destination) {
                Label(title, systemImage: systemImage)
            }
        }
    }

    private static var version: String {
        (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String) ?? "1.0"
    }
}
