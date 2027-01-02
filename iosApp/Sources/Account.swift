import Shared
import SwiftUI
import UIKit
import WebKit

/// The account sheet: the profile with sign in on top, then the account's settings, every settings
/// category and Log out at the foot.
struct AccountView: View {
    @Environment(AppModel.self) private var app: AppModel
    @Environment(\.dismiss) private var dismiss: DismissAction
    @State private var confirmLogout: Bool = false

    var body: some View {
        @Bindable var app: AppModel = app
        return NavigationStack {
            List {
                profileSection
                if app.account != nil {
                    accountSection
                }
                SettingsSections()
                if app.account != nil {
                    logoutSection
                }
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
        .preferredColorScheme(AppSettings.shared.colorScheme)
        .modifier(ConnectLinkAlerts(isActive: true))
        .sheet(isPresented: $app.showLogin) {
            LoginView()
                .environment(app)
        }
        .onChange(of: AppSettings.shared.text(TextSetting.darkMode), initial: true) { (_: String, mode: String) in
            SettingsAppearance.apply(mode)
        }
    }

    /// Avatar and name, or the sign in button, centred on the sheet's own background.
    private var profileSection: some View {
        Section {
            VStack(spacing: 6) {
                AccountAvatar(size: SettingsMetrics.profileAvatar)
                    .background {
                        if app.account != nil, let photo: String = app.accountPhoto {
                            AccountRim(url: photo, size: SettingsMetrics.profileAvatar)
                        }
                    }
                    .padding(.bottom, 6)
                if let name: String = app.account {
                    Text(verbatim: name)
                        .font(Font.title2.bold())
                        .lineLimit(1)
                    Text(verbatim: "YouTube Music")
                        .font(Font.subheadline)
                        .foregroundStyle(.secondary)
                } else {
                    Text(verbatim: "YouTube Music")
                        .font(Font.title2.bold())
                    Text("login_prompt")
                        .font(Font.subheadline)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                    Button {
                        app.signIn()
                    } label: {
                        Text("sign_in")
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
            // Room above the picture for the rim light's bloom, which the list row would clip.
            .padding(.top, 20)
            .padding(.bottom, 4)
            .listRowBackground(Color.clear)
            .listRowInsets(EdgeInsets())
        }
    }

    private var accountSection: some View {
        Section {
            Button {
                app.signIn(switchingChannel: true)
            } label: {
                Label {
                    Text("youtube_channel")
                        .foregroundStyle(Color.primary)
                } icon: {
                    Image(systemName: "person.2.crop.square.stack")
                }
            }
            Toggle(isOn: AppSettings.shared.binding(BoolSetting.ytmSync)) {
                Label("sync_with_youtube", systemImage: "arrow.triangle.2.circlepath")
            }
        }
    }

    private var logoutSection: some View {
        Section {
            Button("action_logout", role: .destructive) {
                confirmLogout = true
            }
            // On the button, so that on iPad the question points at it.
            .confirmationDialog(Text("logout_confirm_message"), isPresented: $confirmLogout, titleVisibility: .visible) {
                Button("action_logout", role: .destructive) {
                    logOut()
                }
            }
        }
    }

    private func logOut() {
        Task {
            await app.signOut()
            // Builds before the login web view had its own store kept the Google session in the default one.
            await WKWebsiteDataStore.default().removeData(
                ofTypes: WKWebsiteDataStore.allWebsiteDataTypes(),
                modifiedSince: .distantPast
            )
        }
    }
}

/// A rim light around the profile picture in its own colours, slowly drifting: a thin bright ring on
/// the edge with a soft bloom outside it. It moves only while on screen, and stands still under Reduce Motion.
private struct AccountRim: View {
    let url: String
    let size: CGFloat

    @Environment(\.accessibilityReduceMotion) private var reduceMotion: Bool
    @State private var visible: Bool = false

    /// Wide enough that the blurred bloom fades out before the drawing's square edge.
    private static let margin: CGFloat = 22

    var body: some View {
        DynamicBackground(
            url: url,
            paused: reduceMotion || !visible,
            speed: 0.25,
            warp: 1,
            saturation: 1.8,
            brightness: 1.2,
            blurPasses: 12,
            sharesNowPlaying: false
        )
        .frame(width: size + 2 * Self.margin, height: size + 2 * Self.margin)
        .mask {
            ZStack {
                Circle()
                    .strokeBorder(lineWidth: 2.5)
                    .padding(Self.margin - 1.5)
                Circle()
                    .strokeBorder(lineWidth: 6)
                    .padding(Self.margin - 5)
                    .blur(radius: 4)
                    .opacity(0.7)
            }
        }
        .onAppear {
            visible = true
        }
        .onDisappear {
            visible = false
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

// MARK: - Shared pieces

private enum SettingsMetrics {
    /// 52 pt rows.
    static let rowHeight: CGFloat = 52
    static let profileAvatar: CGFloat = 76
}

@MainActor
enum SettingsAppearance {
    /// `value` is one of Android's DarkMode names: ON, OFF or AUTO. SwiftUI's preferredColorScheme
    /// would only reach the sheet, so the windows are overridden instead.
    static func apply(_ value: String) {
        let style: UIUserInterfaceStyle
        if value == "ON" {
            style = UIUserInterfaceStyle.dark
        } else if value == "OFF" {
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

/// A text setting that is stored when return is pressed, not while typing: what reads these settings
/// reconnects on every change. A value that is not valid is dropped for the stored one.
private struct SettingsCommitField: View {
    let title: LocalizedStringKey
    let setting: TextSetting
    /// Shown while nothing is stored.
    var fallback: String = ""
    /// Gets what was typed without the surrounding spaces.
    let isValid: (String) -> Bool

    @State private var draft: String = ""

    var body: some View {
        TextField(title, text: $draft)
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .onAppear {
                draft = shown
            }
            .onSubmit {
                let value: String = draft.trimmingCharacters(in: .whitespacesAndNewlines)
                if isValid(value) {
                    AppSettings.shared.set(setting, to: value)
                }
                draft = shown
            }
    }

    private var shown: String {
        let stored: String = AppSettings.shared.text(setting)
        return stored.isEmpty ? fallback : stored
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
                SettingsLink("backup_restore", systemImage: "arrow.triangle.2.circlepath") {
                    BackupSettingsPage()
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
                SettingsLink("connect_title", systemImage: "macbook.and.iphone") {
                    ConnectSettingsPage()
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
            }
        }
    }
}

// MARK: - Appearance

private struct AppearanceSettingsPage: View {
    private let settings: AppSettings = AppSettings.shared

    var body: some View {
        Form {
            themeSection
            playerSection
            miscSection
            playlistsSection
        }
        .navigationTitle("appearance")
        .navigationBarTitleDisplayMode(.inline)
    }

    // The tags of the pickers on these pages are the names of Android's enum constants, which is what is stored.

    private var themeSection: some View {
        Section {
            Picker("dark_theme", selection: settings.binding(TextSetting.darkMode)) {
                Text("dark_theme_follow_system").tag("AUTO")
                Text("dark_theme_on").tag("ON")
                Text("dark_theme_off").tag("OFF")
            }
        } header: {
            Text("theme")
        }
    }

    private var playerSection: some View {
        Section {
            Picker("player_background_style", selection: settings.binding(TextSetting.playerBackgroundStyle)) {
                Text("follow_theme").tag("DEFAULT")
                Text("gradient").tag("GRADIENT")
                Text("player_background_blur").tag("BLUR")
                Text("player_background_dynamic").tag("DYNAMIC")
            }
            if settings.text(TextSetting.playerBackgroundStyle) == "DYNAMIC" {
                NavigationLink {
                    DynamicBackgroundSettingsPage()
                } label: {
                    Text("dynamic_background_settings")
                }
            }
            SettingsToggle("enable_swipe_thumbnail", isOn: settings.binding(BoolSetting.swipeThumbnail))
        } header: {
            Text("player")
        }
    }

    private var miscSection: some View {
        Section {
            Picker("default_open_tab", selection: settings.binding(TextSetting.defaultOpenTab)) {
                Text("home").tag("HOME")
                Text("search").tag("SEARCH")
                Text("filter_library").tag("LIBRARY")
            }
            Picker("grid_cell_size", selection: settings.binding(TextSetting.gridItemSize)) {
                Text("big").tag("BIG")
                Text("small").tag("SMALL")
            }
        } header: {
            Text("misc")
        }
    }

    private var playlistsSection: some View {
        Section {
            SettingsToggle("show_liked_playlist", isOn: settings.binding(BoolSetting.showLikedPlaylist))
            SettingsToggle("show_downloaded_playlist", isOn: settings.binding(BoolSetting.showDownloadedPlaylist))
            SettingsToggle("show_cached_playlist", isOn: settings.binding(BoolSetting.showCachedPlaylist))
            SettingsToggle("show_top_playlist", isOn: settings.binding(BoolSetting.showTopPlaylist))
        } header: {
            Text("auto_playlists")
        }
    }
}

/// Android's Dynamic background settings, with its ranges and steps. Android has no reset here either.
private struct DynamicBackgroundSettingsPage: View {
    var body: some View {
        Form {
            Section {
                DynamicBackgroundSlider(title: "dynamic_background_speed", setting: FloatSetting.dynamicBackgroundSpeed, range: 0.25...3, step: 0.25) { (value: Float) in
                    String(format: "%.2f×", value)
                }
                DynamicBackgroundSlider(title: "dynamic_background_warp", setting: FloatSetting.dynamicBackgroundWarp, range: 0...2, step: 0.1) { (value: Float) in
                    String(format: "%.1f", value)
                }
            } header: {
                Text("dynamic_background_motion")
            }
            Section {
                SettingsToggle("dynamic_background_beat", isOn: AppSettings.shared.binding(BoolSetting.dynamicBackgroundBeat))
                if AppSettings.shared.isOn(BoolSetting.dynamicBackgroundBeat) {
                    DynamicBackgroundSlider(title: "dynamic_background_beat_strength", setting: FloatSetting.dynamicBackgroundBeatStrength, range: 0.1...1, step: 0.05) { (value: Float) in
                        "\(Int((value * 100).rounded()))%"
                    }
                }
            }
            Section {
                DynamicBackgroundSlider(title: "dynamic_background_blur", setting: FloatSetting.dynamicBackgroundBlur, range: 0...16, step: 1) { (value: Float) in
                    "\(Int(value.rounded()))"
                }
                DynamicBackgroundSlider(title: "dynamic_background_saturation", setting: FloatSetting.dynamicBackgroundSaturation, range: 0...3, step: 0.1) { (value: Float) in
                    String(format: "%.1f×", value)
                }
                DynamicBackgroundSlider(title: "dynamic_background_brightness", setting: FloatSetting.dynamicBackgroundBrightness, range: 0.3...1, step: 0.05) { (value: Float) in
                    "\(Int((value * 100).rounded()))%"
                }
            } header: {
                Text("dynamic_background_color")
            }
        }
        .navigationTitle("dynamic_background_settings")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// Writes the setting when the thumb is let go, as Android does, so that the Blur slider does not
/// rebuild the texture at every step.
private struct DynamicBackgroundSlider: View {
    let title: LocalizedStringKey
    let setting: FloatSetting
    let range: ClosedRange<Float>
    let step: Float
    let label: (Float) -> String

    @State private var editing: Bool = false
    @State private var dragged: Float?

    var body: some View {
        let settings: AppSettings = AppSettings.shared
        let value: Float = dragged ?? settings.float(setting)
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text(title)
                Spacer(minLength: 8)
                Text(verbatim: label(value))
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
            }
            Slider(
                value: Binding<Float>(
                    get: { dragged ?? settings.float(setting) },
                    set: { (value: Float) in
                        // VoiceOver adjusts without an edit, so that change is written at once.
                        if editing {
                            dragged = value
                        } else {
                            settings.set(setting, to: value)
                        }
                    }
                ),
                in: range,
                step: step,
                onEditingChanged: { (isEditing: Bool) in
                    editing = isEditing
                    if !isEditing, let dragged {
                        settings.set(setting, to: dragged)
                        self.dragged = nil
                    }
                }
            )
        }
    }
}

// MARK: - Player and audio

private struct PlayerSettingsPage: View {
    @Environment(PlayerModel.self) private var player: PlayerModel
    private let settings: AppSettings = AppSettings.shared

    var body: some View {
        Form {
            qualitySection
            audioSection
            queueSection
            miscSection
        }
        .navigationTitle("player_and_audio")
        .navigationBarTitleDisplayMode(.inline)
        .task {
            for await format in SettingsKt.playingStreamFormat() {
                playingFormat = format
            }
        }
    }

    /// The stream the current song plays from, e.g. "AAC 128 kbps".
    @State private var playingFormat: String?

    private var qualitySection: some View {
        Section {
            qualityPicker("audio_quality", setting: TextSetting.audioQuality)
            qualityPicker("download_audio_quality", setting: TextSetting.downloadAudioQuality)
        } footer: {
            VStack(alignment: .leading, spacing: 4) {
                Text("audio_quality_ios_footer")
                if let playingFormat: String = playingFormat {
                    Text(verbatim: String(format: String(localized: "audio_quality_playing_now"), playingFormat))
                }
            }
        }
    }

    private func qualityPicker(_ title: LocalizedStringKey, setting: TextSetting) -> some View {
        Picker(title, selection: settings.binding(setting)) {
            Text("audio_quality_auto").tag("AUTO")
            Text("audio_quality_high").tag("HIGH")
            Text("audio_quality_low").tag("LOW")
        }
    }

    private var audioSection: some View {
        Section {
            SettingsToggle("crossfade", detail: "crossfade_desc", isOn: settings.binding(BoolSetting.crossfade))
            if settings.isOn(BoolSetting.crossfade) {
                crossfadeRow
                SettingsToggle(
                    "crossfade_gapless",
                    detail: "crossfade_gapless_desc",
                    isOn: settings.binding(BoolSetting.crossfadeGapless)
                )
            }
            SettingsToggle("audio_normalization", isOn: settings.binding(BoolSetting.audioNormalization))
            NavigationLink {
                EqualizerSettingsPage()
            } label: {
                Text("equalizer")
            }
        } header: {
            Text("player")
        }
    }

    private var crossfadeRow: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text("crossfade_duration")
                Spacer(minLength: 8)
                Text(verbatim: "\(Int(settings.float(FloatSetting.crossfadeDuration))) s")
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
            }
            Slider(value: crossfadeSeconds, in: 1...15, step: 1)
        }
    }

    private var crossfadeSeconds: Binding<Float> {
        Binding<Float>(
            get: { settings.float(FloatSetting.crossfadeDuration) },
            set: { (value: Float) in settings.set(FloatSetting.crossfadeDuration, to: value) }
        )
    }

    private var queueSection: some View {
        Section {
            SettingsToggle("persistent_queue", detail: "persistent_queue_desc", isOn: settings.binding(BoolSetting.persistentQueue))
            SettingsToggle(
                "remember_shuffle_and_repeat",
                detail: "remember_shuffle_and_repeat_desc",
                isOn: settings.binding(BoolSetting.rememberShuffleAndRepeat)
            )
            SettingsToggle(
                "auto_skip_next_on_error",
                detail: "auto_skip_next_on_error_desc",
                isOn: settings.binding(BoolSetting.autoSkipNextOnError)
            )
            Picker(selection: settings.binding(TextSetting.longVideos)) {
                Text("long_videos_ask").tag("ASK")
                Text("long_videos_split").tag("SPLIT")
                Text("long_videos_keep").tag("KEEP")
            } label: {
                Text("long_videos")
                Text("long_videos_desc")
            }
            SettingsToggle(
                "auto_download_on_like",
                detail: "auto_download_on_like_desc",
                isOn: settings.binding(BoolSetting.autoDownloadOnLike)
            )
        } header: {
            Text("queue")
        }
    }

    private var miscSection: some View {
        Section {
            SettingsToggle("keep_screen_on_when_player_is_expanded", isOn: settings.binding(BoolSetting.keepScreenOn))
        } header: {
            Text("misc")
        }
    }
}

// MARK: - Content

private struct ContentSettingsPage: View {
    private let settings: AppSettings = AppSettings.shared

    private static let languages: [SettingOption] = SettingsKt.contentLanguages()
    private static let countries: [SettingOption] = SettingsKt.contentCountries()

    var body: some View {
        Form {
            regionSection
            filteringSection
            homeSection
            playlistsSection
            artistSection
        }
        .navigationTitle("content")
        .navigationBarTitleDisplayMode(.inline)
    }

    private var regionSection: some View {
        Section {
            Picker("content_language", selection: settings.binding(TextSetting.contentLanguage)) {
                Text("system_default").tag(SettingsKt.systemDefaultOption())
                ForEach(ContentSettingsPage.languages, id: \.code) { (language: SettingOption) in
                    Text(verbatim: language.name).tag(language.code)
                }
            }
            Picker("content_country", selection: settings.binding(TextSetting.contentCountry)) {
                Text("system_default").tag(SettingsKt.systemDefaultOption())
                ForEach(ContentSettingsPage.countries, id: \.code) { (country: SettingOption) in
                    Text(verbatim: country.name).tag(country.code)
                }
            }
        } header: {
            Text("content_region")
        } footer: {
            Text("content_locale_reload_note")
        }
    }

    private var filteringSection: some View {
        Section {
            SettingsToggle("hide_explicit", isOn: settings.binding(BoolSetting.hideExplicit))
            SettingsToggle("hide_video_songs", isOn: settings.binding(BoolSetting.hideVideoSongs))
            SettingsToggle("hide_youtube_shorts", isOn: settings.binding(BoolSetting.hideYoutubeShorts))
        } header: {
            Text("content_filtering")
        }
    }

    private var homeSection: some View {
        Section {
            Picker("set_quick_picks", selection: settings.binding(TextSetting.quickPicks)) {
                Text("quick_picks").tag("QUICK_PICKS")
                Text("last_song_listened").tag("LAST_LISTEN")
            }
            SettingsToggle(
                "randomize_home_order",
                detail: "randomize_home_order_desc",
                isOn: settings.binding(BoolSetting.randomizeHomeOrder)
            )
        } header: {
            Text("home")
        }
    }

    private var playlistsSection: some View {
        Section {
            Picker("add_to_playlist_position", selection: settings.binding(TextSetting.addToPlaylistPosition)) {
                Text("playlist_position_beginning").tag("BEGINNING")
                Text("playlist_position_end").tag("END")
            }
            SettingsStepper(title: "top_length", suffix: "", range: 1...100, step: 1, value: topSize)
        } header: {
            Text("playlists")
        }
    }

    /// Stored as text, as on Android.
    private var topSize: Binding<Int> {
        Binding<Int>(
            get: { Int(settings.text(TextSetting.topSize)) ?? 50 },
            set: { (value: Int) in settings.set(TextSetting.topSize, to: String(value)) }
        )
    }

    private var artistSection: some View {
        Section {
            SettingsToggle("show_artist_description", isOn: settings.binding(BoolSetting.showArtistDescription))
            SettingsToggle("show_artist_subscriber_count", isOn: settings.binding(BoolSetting.showArtistSubscriberCount))
            SettingsToggle("show_artist_monthly_listeners", isOn: settings.binding(BoolSetting.showMonthlyListeners))
        } header: {
            Text("artist_page_settings")
        }
    }
}

// MARK: - Lyrics

/// Android's lyrics settings, gathered on one page: providers and their order, display (with the
/// Accompanist page), romanization and translation, and behavior.
private struct LyricsSettingsPage: View {
    private let settings: AppSettings = AppSettings.shared
    /// The same switches as the round buttons beside the lyrics.
    @AppStorage("lyrics.showsTranslation") private var showsTranslation: Bool = true
    @AppStorage("lyrics.showsRomanization") private var showsRomanization: Bool = true

    /// In LyricsProviderRegistry's default order.
    private static let providers: [(setting: BoolSetting, title: LocalizedStringKey, detail: LocalizedStringKey)] = [
        (BoolSetting.enableBetterLyrics, "enable_better_lyrics", "enable_better_lyrics_desc"),
        (BoolSetting.enableAmll, "enable_amll", "enable_amll_desc"),
        (BoolSetting.enableUnison, "enable_unison", "enable_unison_desc"),
        (BoolSetting.enableLrclib, "enable_lrclib", "enable_lrclib_desc"),
        (BoolSetting.enableKugou, "enable_kugou", "enable_kugou_desc"),
        (BoolSetting.enablePaxsenix, "enable_paxsenix", "enable_paxsenix_desc"),
        (BoolSetting.enableLyricsPlus, "enable_lyricsplus", "enable_lyricsplus_desc"),
        (BoolSetting.enableZemer, "enable_zemer", "enable_zemer_desc"),
        (BoolSetting.enableLrcmux, "enable_lrcmux", "enable_lrcmux_desc"),
        (BoolSetting.enableLrcred, "enable_lrcred", "enable_lrcred_desc")
    ]

    var body: some View {
        Form {
            providerSection
            displaySection
            accompanistSection
            languageSection
            romanizationSection
            translationSection
            behaviorSection
        }
        .navigationTitle("lyrics")
        .navigationBarTitleDisplayMode(.inline)
    }

    private var providerSection: some View {
        Section {
            ForEach(LyricsSettingsPage.providers.indices, id: \.self) { (index: Int) in
                let provider: (setting: BoolSetting, title: LocalizedStringKey, detail: LocalizedStringKey) = LyricsSettingsPage.providers[index]
                SettingsToggle(provider.title, detail: provider.detail, isOn: settings.binding(provider.setting))
            }
            SettingsLink("lyrics_provider_priority", systemImage: "arrow.up.arrow.down") {
                LyricsProviderOrderPage()
            }
        } header: {
            Text("lyrics_provider_selection")
        } footer: {
            Text("youtube_music_lyrics_note")
        }
    }

    private var displaySection: some View {
        Section {
            Picker("lyrics_text_position", selection: settings.binding(TextSetting.lyricsTextPosition)) {
                Text("left").tag("LEFT")
                Text("center").tag("CENTER")
                Text("right").tag("RIGHT")
            }
            Picker("lyrics_animation_style_title", selection: settings.binding(TextSetting.lyricsAnimationStyle)) {
                Text("lyrics_animation_none").tag("NONE")
                Text("lyrics_animation_fade").tag("FADE")
                Text("lyrics_animation_glow").tag("GLOW")
                Text("lyrics_animation_slide").tag("SLIDE")
                Text("lyrics_animation_karaoke").tag("KARAOKE")
                Text("lyrics_animation_apple").tag("APPLE")
            }
            SettingsStepper(title: "lyrics_text_size", suffix: " pt", range: 20...44, step: 2, value: textSize)
            SettingsStepper(title: "lyrics_line_spacing", suffix: " %", range: 100...200, step: 10, value: lineSpacing)
            SettingsToggle("lyrics_glow_effect", detail: "lyrics_glow_effect_desc", isOn: settings.binding(BoolSetting.lyricsGlow))
        } header: {
            Text("appearance")
        }
    }

    private var accompanistSection: some View {
        Section {
            SettingsToggle("accompanist_lyrics", detail: "accompanist_lyrics_desc", isOn: settings.binding(BoolSetting.accompanistLyrics))
            if settings.isOn(BoolSetting.accompanistLyrics) {
                SettingsLink("accompanist_settings", systemImage: "music.mic") {
                    AccompanistSettingsPage()
                }
            }
            SettingsToggle(
                "respect_agent_positioning",
                detail: "respect_agent_positioning_desc",
                isOn: settings.binding(BoolSetting.respectAgentPositioning)
            )
        }
    }

    private var languageSection: some View {
        Section {
            SettingsToggle("lyrics_romanize_title", isOn: $showsRomanization)
            SettingsToggle("lyrics_translation", isOn: $showsTranslation)
            SettingsStepper(title: "lyrics_romanization_size", suffix: " %", range: 70...160, step: 10, value: percent(FloatSetting.lyricsRomanizationScale))
            SettingsStepper(title: "lyrics_translation_size", suffix: " %", range: 70...160, step: 10, value: percent(FloatSetting.lyricsTranslationScale))
        }
    }

    /// A multiple stored as a float, shown as a percentage.
    private func percent(_ setting: FloatSetting) -> Binding<Int> {
        Binding<Int>(
            get: { Int((settings.float(setting) * 100).rounded()) },
            set: { (value: Int) in settings.set(setting, to: Float(value) / 100) }
        )
    }

    /// Android's target languages for AI translation.
    private static let translationLanguages: [String] = [
        "en", "es", "fr", "de", "it", "pt", "ru", "ja", "ko", "zh", "ar", "hi", "bn", "pa", "tr", "vi", "th", "id", "pl", "nl", "sv", "uk"
    ]

    /// Android's AI settings: the provider and its key, the model, the language and the mode.
    private var translationSection: some View {
        let provider: String = settings.text(TextSetting.aiProvider)
        return Section {
            Picker("ai_provider", selection: Binding<String>(
                get: { settings.text(TextSetting.aiProvider) },
                set: { (value: String) in SettingsKt.setAiProvider(provider: value) }
            )) {
                ForEach(SettingsKt.aiProviders, id: \.self) { (name: String) in
                    Text(verbatim: name).tag(name)
                }
            }
            if provider == "DeepL" {
                SecureField("ai_api_key", text: settings.binding(TextSetting.deeplApiKey))
                Picker("ai_deepl_formality", selection: settings.binding(TextSetting.deeplFormality)) {
                    Text("ai_deepl_formality_default").tag("default")
                    Text("ai_deepl_formality_more").tag("more")
                    Text("ai_deepl_formality_less").tag("less")
                }
            } else {
                SecureField("ai_api_key", text: settings.binding(TextSetting.aiApiKey))
                LabeledContent("ai_model") {
                    TextField("ai_model", text: settings.binding(TextSetting.aiModel))
                        .multilineTextAlignment(.trailing)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                }
                if provider == "Custom" {
                    LabeledContent("ai_base_url") {
                        TextField("ai_base_url", text: settings.binding(TextSetting.aiBaseUrl))
                            .multilineTextAlignment(.trailing)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .keyboardType(.URL)
                    }
                }
                Picker("ai_translation_mode", selection: settings.binding(TextSetting.translateMode)) {
                    Text("ai_translation_literal").tag("Literal")
                    Text("ai_translation_transcribed").tag("Transcribed")
                }
            }
            Picker("ai_target_language", selection: settings.binding(TextSetting.translateLanguage)) {
                ForEach(LyricsSettingsPage.translationLanguages, id: \.self) { (code: String) in
                    Text(verbatim: Locale.current.localizedString(forLanguageCode: code) ?? code).tag(code)
                }
            }
        } header: {
            Text("ai_lyrics_translation")
        }
    }

    /// Android's languages to romanize when the lyrics bring no romanization of their own.
    private var romanizationSection: some View {
        let stored: String = settings.text(TextSetting.lyricsRomanizeList)
        return Section {
            ForEach(SettingsKt.romanizeLanguages(stored: stored), id: \.name) { (language: RomanizeLanguage) in
                Toggle(
                    isOn: Binding<Bool>(
                        get: { language.isOn },
                        set: { (isOn: Bool) in
                            settings.set(TextSetting.lyricsRomanizeList, to: SettingsKt.romanizeListWith(stored: settings.text(TextSetting.lyricsRomanizeList), name: language.name, isOn: isOn))
                        }
                    )
                ) {
                    Text(verbatim: language.name)
                }
            }
            SettingsToggle("line_by_line_option_title", isOn: settings.binding(BoolSetting.lyricsRomanizeCyrillicByLine))
            Picker("chinese_reading", selection: settings.binding(TextSetting.chineseReading)) {
                Text("chinese_reading_mandarin").tag("MANDARIN")
                Text("chinese_reading_mandarin_taiwan").tag("MANDARIN_TAIWAN")
                Text("chinese_reading_cantonese").tag("CANTONESE")
            }
            SettingsToggle("lyrics_furigana", isOn: settings.binding(BoolSetting.lyricsFurigana))
        } header: {
            Text("lyrics_romanization")
        }
    }

    private var behaviorSection: some View {
        Section {
            SettingsToggle("lyrics_click_change", isOn: settings.binding(BoolSetting.lyricsClick))
            SettingsToggle("lyrics_auto_scroll", isOn: settings.binding(BoolSetting.lyricsScroll))
        } header: {
            Text("lyrics_behavior")
        }
    }

    private var textSize: Binding<Int> {
        Binding<Int>(
            get: { Int(settings.float(FloatSetting.lyricsTextSize).rounded()) },
            set: { (value: Int) in settings.set(FloatSetting.lyricsTextSize, to: Float(value)) }
        )
    }

    /// Stored as a multiple of the line height (1.3), shown as a percentage.
    private var lineSpacing: Binding<Int> {
        Binding<Int>(
            get: { Int((settings.float(FloatSetting.lyricsLineSpacing) * 100).rounded()) },
            set: { (value: Int) in settings.set(FloatSetting.lyricsLineSpacing, to: Float(value) / 100) }
        )
    }
}

/// Android's provider priority: the switched-on providers, dragged into order.
private struct LyricsProviderOrderPage: View {
    @State private var providers: [LyricsProviderOption] = []

    var body: some View {
        List {
            Section {
                ForEach(providers, id: \.id) { (provider: LyricsProviderOption) in
                    Text(verbatim: provider.name)
                }
                .onMove { (from: IndexSet, to: Int) in
                    providers.move(fromOffsets: from, toOffset: to)
                    SettingsKt.setLyricsProviderOrder(enabledIds: providers.map { (provider: LyricsProviderOption) -> String in provider.id })
                }
            } footer: {
                Text("lyrics_provider_priority_desc")
            }
        }
        .environment(\.editMode, .constant(EditMode.active))
        .navigationTitle("lyrics_provider_priority")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear {
            providers = SettingsKt.enabledLyricsProviders()
        }
    }
}

/// Android's Accompanist settings, with its ranges, steps and labels; sliders write when let go, as there.
private struct AccompanistSettingsPage: View {
    private let settings: AppSettings = AppSettings.shared

    var body: some View {
        Form {
            Section {
                DynamicBackgroundSlider(title: "accompanist_font_size", setting: FloatSetting.accompanistFontSize, range: 20...48, step: 1) { (value: Float) in
                    "\(Int(value.rounded())) pt"
                }
                DynamicBackgroundSlider(title: "accompanist_line_height", setting: FloatSetting.accompanistLineHeight, range: 1...2, step: 0.1) { (value: Float) in
                    String(format: "%.1f×", value)
                }
                DynamicBackgroundSlider(title: "accompanist_item_spacing", setting: FloatSetting.accompanistItemSpacing, range: 0...32, step: 2) { (value: Float) in
                    "\(Int(value.rounded())) pt"
                }
            } header: {
                Text("accompanist_text_and_spacing")
            }
            Section {
                SettingsToggle("accompanist_blur", isOn: settings.binding(BoolSetting.accompanistBlur))
                DynamicBackgroundSlider(title: "accompanist_blur_strength", setting: FloatSetting.accompanistBlurStrength, range: 0.5...8, step: 0.5) { (value: Float) in
                    String(format: "%.1f", value)
                }
                .disabled(!settings.isOn(BoolSetting.accompanistBlur))
                SettingsToggle(
                    "accompanist_additive_blend",
                    detail: "accompanist_additive_blend_desc",
                    isOn: settings.binding(BoolSetting.accompanistAdditiveBlend)
                )
                DynamicBackgroundSlider(title: "accompanist_sung_line_opacity", setting: FloatSetting.accompanistSungLineOpacity, range: 0...1, step: 0.05) { (value: Float) in
                    "\(Int((value * 100).rounded()))%"
                }
            } header: {
                Text("accompanist_effects")
            }
            Section {
                DynamicBackgroundSlider(title: "accompanist_focus_position", setting: FloatSetting.accompanistFocusPosition, range: 0.1...0.6, step: 0.05) { (value: Float) in
                    "\(Int((value * 100).rounded()))%"
                }
                DynamicBackgroundSlider(title: "accompanist_scroll_duration", setting: FloatSetting.accompanistScrollDuration, range: 200...1200, step: 50) { (value: Float) in
                    "\(Int(value.rounded())) ms"
                }
                DynamicBackgroundSlider(title: "accompanist_auto_resume", setting: FloatSetting.accompanistAutoResume, range: 0...10, step: 1) { (value: Float) in
                    Int(value.rounded()) == 0 ? String(localized: "accompanist_auto_resume_off") : "\(Int(value.rounded())) s"
                }
            } header: {
                Text("accompanist_scrolling")
            }
        }
        .navigationTitle("accompanist_settings")
        .navigationBarTitleDisplayMode(.inline)
    }
}

// MARK: - Privacy

private struct PrivacySettingsPage: View {
    private let settings: AppSettings = AppSettings.shared

    var body: some View {
        Form {
            Section {
                PauseHistoryToggle(
                    title: "pause_listen_history",
                    question: "clear_listen_history_confirm",
                    isOn: settings.binding(BoolSetting.pauseListenHistory),
                    clear: { SettingsKt.clearListenHistory() }
                )
            } header: {
                Text("listen_history")
            } footer: {
                Text("pause_listen_history_desc")
            }
            Section {
                PauseHistoryToggle(
                    title: "pause_search_history",
                    question: "clear_search_history_confirm",
                    isOn: settings.binding(BoolSetting.pauseSearchHistory),
                    clear: { SearchKt.clearRecentSearches() }
                )
            } header: {
                Text("search_history")
            } footer: {
                Text("pause_search_history_desc")
            }
        }
        .navigationTitle("privacy")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// A pause switch with a Clear button beside it, which asks before clearing.
private struct PauseHistoryToggle: View {
    let title: LocalizedStringKey
    let question: LocalizedStringKey
    @Binding var isOn: Bool
    let clear: () -> Void

    @State private var asking: Bool = false

    var body: some View {
        Toggle(isOn: $isOn) {
            HStack {
                Text(title)
                Spacer(minLength: 8)
                // Borderless, so that only the button and not the whole row reacts.
                Button("clear", role: .destructive) {
                    asking = true
                }
                .buttonStyle(.borderless)
                .confirmationDialog(Text(question), isPresented: $asking, titleVisibility: .visible) {
                    Button("clear", role: .destructive) {
                        clear()
                    }
                    Button("cancel", role: .cancel) {}
                }
            }
        }
    }
}

// MARK: - Storage

private struct StorageSettingsPage: View {
    private let settings: AppSettings = AppSettings.shared
    @State private var songCacheBytes: Int64 = IosSongCacheKt.songCacheSizeBytes()
    @State private var imageCacheBytes: Int = StorageSettingsPage.imageCacheUsage()
    @State private var downloadBytes: Int64 = DownloadsKt.downloadsSizeBytes()

    var body: some View {
        Form {
            usageSection
            downloadsSection
            songCacheSection
            imageCacheSection
        }
        .navigationTitle("storage")
        .navigationBarTitleDisplayMode(.inline)
    }

    /// What the app keeps on the device, split by store, each in the colour of its own bar below.
    private var usageSection: some View {
        let parts: [(title: LocalizedStringKey, bytes: Int64, color: Color)] = usageParts
        let sizes: [Int64] = parts.map { (part: (title: LocalizedStringKey, bytes: Int64, color: Color)) -> Int64 in part.bytes }
        let filledCount: Int = sizes.filter { (bytes: Int64) -> Bool in bytes > 0 }.count
        let total: Int64 = sizes.reduce(0, +)
        return Section {
            VStack(alignment: .leading, spacing: 10) {
                Text(verbatim: String(format: String(localized: "size_used"), StorageSettingsPage.size(total)))
                    .font(Theme.Fonts.headline)
                GeometryReader { (proxy: GeometryProxy) in
                    let gap: CGFloat = 2
                    let width: CGFloat = max(proxy.size.width - gap * CGFloat(max(filledCount - 1, 0)), 0)
                    HStack(spacing: gap) {
                        ForEach(parts.indices, id: \.self) { (index: Int) in
                            if parts[index].bytes > 0 {
                                parts[index].color
                                    .frame(width: width * CGFloat(parts[index].bytes) / CGFloat(max(total, 1)))
                            }
                        }
                    }
                }
                .frame(height: 12)
                .background(Color.secondary.opacity(0.2))
                .clipShape(Capsule())
            }
            .padding(.vertical, 6)
            ForEach(parts.indices, id: \.self) { (index: Int) in
                LabeledContent {
                    Text(verbatim: StorageSettingsPage.size(parts[index].bytes))
                        .monospacedDigit()
                } label: {
                    HStack(spacing: 8) {
                        Circle()
                            .fill(parts[index].color)
                            .frame(width: 10, height: 10)
                        Text(parts[index].title)
                    }
                }
            }
        } header: {
            Text("storage")
        }
    }

    private var usageParts: [(title: LocalizedStringKey, bytes: Int64, color: Color)] {
        var parts: [(title: LocalizedStringKey, bytes: Int64, color: Color)] = []
        parts.append((title: "downloaded_songs", bytes: downloadBytes, color: StorageSettingsPage.downloadsColor))
        parts.append((title: "song_cache", bytes: songCacheBytes, color: StorageSettingsPage.songCacheColor))
        parts.append((title: "image_cache", bytes: Int64(imageCacheBytes), color: StorageSettingsPage.imageCacheColor))
        return parts
    }

    private static let downloadsColor: Color = Theme.accent
    private static let songCacheColor: Color = Color.orange
    private static let imageCacheColor: Color = Color.teal

    // Sizes are stored in megabytes, as on Android.

    private var songCacheSection: some View {
        Section {
            SettingsToggle("enable_song_cache", detail: "enable_song_cache_desc", isOn: settings.binding(BoolSetting.enableSongCache))
            Picker("max_song_cache_size", selection: settings.binding(IntSetting.maxSongCacheSize)) {
                Text(verbatim: "512 MB").tag(512)
                Text(verbatim: "1 GB").tag(1024)
                Text(verbatim: "2 GB").tag(2048)
                Text(verbatim: "4 GB").tag(4096)
                Text("unlimited").tag(-1)
            }
            .disabled(!settings.isOn(BoolSetting.enableSongCache))
            cacheBar(used: songCacheBytes, megabytes: settings.int(IntSetting.maxSongCacheSize), color: StorageSettingsPage.songCacheColor)
            SettingsClearButton(
                title: "clear_song_cache",
                question: "clear_song_cache_dialog",
                action: {
                    IosSongCacheKt.clearSongCache()
                    songCacheBytes = 0
                }
            )
        } header: {
            Text("song_cache")
        }
    }

    private var downloadsSection: some View {
        Section {
            usageRow(StorageSettingsPage.size(downloadBytes))
            SettingsClearButton(
                title: "clear_all_downloads",
                question: "clear_downloads_dialog",
                action: {
                    DownloadsKt.removeAllDownloads()
                    downloadBytes = 0
                }
            )
        } header: {
            Text("downloaded_songs")
        }
    }

    private var imageCacheSection: some View {
        Section {
            Picker("max_image_cache_size", selection: settings.binding(IntSetting.maxImageCacheSize)) {
                Text(verbatim: "128 MB").tag(128)
                Text(verbatim: "256 MB").tag(256)
                Text(verbatim: "512 MB").tag(512)
                Text(verbatim: "1 GB").tag(1024)
            }
            cacheBar(used: Int64(imageCacheBytes), megabytes: settings.int(IntSetting.maxImageCacheSize), color: StorageSettingsPage.imageCacheColor)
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

    /// The cache's use against its limit, as on Android; a cache with no limit shows its size only.
    @ViewBuilder
    private func cacheBar(used: Int64, megabytes: Int, color: Color) -> some View {
        if megabytes > 0 {
            let limit: Int64 = Int64(megabytes) * 1024 * 1024
            VStack(alignment: .leading, spacing: 6) {
                ProgressView(value: Double(min(used, limit)), total: Double(limit))
                    .tint(color)
                Text(verbatim: "\(StorageSettingsPage.size(used)) / \(StorageSettingsPage.size(limit))")
                    .font(Theme.Fonts.footnote)
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
            }
            .padding(.vertical, 4)
        } else {
            usageRow(StorageSettingsPage.size(used))
        }
    }

    private static func size(_ bytes: Int64) -> String {
        ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file)
    }

    /// Artwork is loaded through the shared URL cache; only its disk part is stored and capped by the limit.
    private nonisolated static func imageCacheUsage() -> Int {
        URLCache.shared.currentDiskUsage
    }
}

// MARK: - Last.fm

private struct LastFMSettingsPage: View {
    private let settings: AppSettings = AppSettings.shared
    /// False in a build made without the Last.fm API key and secret.
    private let hasKeys: Bool = LastFmKt.lastFmHasKeys()
    @State private var showLogin: Bool = false

    /// Empty when logged out.
    private var username: String {
        settings.text(TextSetting.lastfmUsername)
    }

    var body: some View {
        Form {
            accountSection
            optionsSection
            scrobblingSection
        }
        .navigationTitle("lastfm_integration")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: $showLogin) {
            LastFMLoginSheet()
        }
    }

    private var accountSection: some View {
        Section {
            if username.isEmpty {
                Text("not_logged_in").foregroundStyle(.secondary)
                Button("action_login") {
                    showLogin = true
                }
                .disabled(!hasKeys)
            } else {
                Label {
                    Text(verbatim: username)
                } icon: {
                    Image(systemName: "person.crop.circle.fill")
                }
                Button("action_logout", role: .destructive) {
                    Task {
                        try? await LastFmKt.lastFmLogout()
                    }
                }
            }
        } header: {
            Text("account")
        } footer: {
            if !hasKeys {
                Text("lastfm_no_keys")
            }
        }
    }

    private var optionsSection: some View {
        Section {
            SettingsToggle("enable_scrobbling", isOn: settings.binding(BoolSetting.lastfmScrobbling))
            SettingsToggle("lastfm_now_playing", isOn: settings.binding(BoolSetting.lastfmNowPlaying))
            SettingsToggle(
                "last_fm_send_likes",
                detail: "last_fm_send_likes_description",
                isOn: settings.binding(BoolSetting.lastfmSendLikes)
            )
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
                value: settings.binding(IntSetting.scrobbleMinSongDuration)
            )
            SettingsStepper(
                title: "scrobble_delay_percent",
                suffix: "%",
                range: 30...90,
                step: 10,
                value: delayPercent
            )
            SettingsStepper(
                title: "scrobble_delay_minutes",
                suffix: "",
                range: 1...8,
                step: 1,
                value: delayMinutes
            )
        } header: {
            Text("scrobbling_configuration")
        } footer: {
            Text("lastfm_scrobbling_footer")
        }
        .disabled(username.isEmpty || !settings.isOn(BoolSetting.lastfmScrobbling))
    }

    /// Stored as a share of the track, 0 to 1.
    private var delayPercent: Binding<Int> {
        Binding<Int>(
            get: { Int((settings.float(FloatSetting.scrobbleDelayPercent) * 100).rounded()) },
            set: { (value: Int) in settings.set(FloatSetting.scrobbleDelayPercent, to: Float(value) / 100) }
        )
    }

    /// Stored in seconds.
    private var delayMinutes: Binding<Int> {
        Binding<Int>(
            get: { settings.int(IntSetting.scrobbleDelaySeconds) / 60 },
            set: { (value: Int) in settings.set(IntSetting.scrobbleDelaySeconds, to: value * 60) }
        )
    }
}

private struct LastFMLoginSheet: View {
    @Environment(\.dismiss) private var dismiss: DismissAction
    @State private var username: String = ""
    @State private var password: String = ""
    @State private var isLoggingIn: Bool = false
    @State private var failure: String?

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
                    let title: LocalizedStringKey = isLoggingIn ? "logging_in" : "login"
                    Button(title) {
                        logIn()
                    }
                    .disabled(trimmedName.isEmpty || password.isEmpty || isLoggingIn)
                } footer: {
                    if let failure: String = failure {
                        Text(verbatim: failure).foregroundStyle(Color.red)
                    }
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

    private func logIn() {
        isLoggingIn = true
        failure = nil
        Task {
            do {
                // Nil when the session was stored; the page then shows the account by itself.
                failure = try await LastFmKt.lastFmLogin(username: trimmedName, password: password)
            } catch {
                failure = String(localized: "login_failed")
            }
            isLoggingIn = false
            if failure == nil {
                dismiss()
            }
        }
    }
}

// MARK: - Listen Together

private struct ListenTogetherSettingsPage: View {
    private let settings: AppSettings = AppSettings.shared
    @State private var showJoin: Bool = false
    @State private var confirmsEnd: Bool = false
    @State private var copiedCode: Bool = false
    @State private var joinCode: String = ""

    var body: some View {
        let state: ListenTogetherUiState? = ListenTogetherModel.shared.state
        let inRoom: Bool = state?.roomCode != nil
        Form {
            usernameSection(inRoom: inRoom)
            if let state: ListenTogetherUiState = state, let roomCode: String = state.roomCode {
                roomSection(state, roomCode: roomCode)
                usersSection(state)
                if state.isHost {
                    requestsSection(
                        "listen_together_join_requests",
                        requests: state.joinRequests,
                        approve: { (id: String) in ListenTogetherKt.approveJoin(userId: id) },
                        reject: { (id: String) in ListenTogetherKt.rejectJoin(userId: id) }
                    )
                    requestsSection(
                        "pending_suggestions",
                        requests: state.suggestions,
                        approve: { (id: String) in ListenTogetherKt.approveSuggestion(id: id) },
                        reject: { (id: String) in ListenTogetherKt.rejectSuggestion(id: id) }
                    )
                }
            } else {
                lobbySection(state)
            }
            optionsSection(inRoom: inRoom)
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

    private func usernameSection(inRoom: Bool) -> some View {
        Section {
            TextField("listen_together_username", text: settings.binding(TextSetting.listenTogetherUsername))
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .disabled(inRoom)
        } header: {
            Text("listen_together_username")
        } footer: {
            if !inRoom {
                Text("listen_together_username_hint")
            }
        }
    }

    private func lobbySection(_ state: ListenTogetherUiState?) -> some View {
        Section {
            Button("listen_together_create_room") {
                ListenTogetherKt.createRoom(username: trimmedName)
            }
            Button("listen_together_join_room") {
                showJoin = true
            }
            statusRows(state)
        } footer: {
            Text("listen_together_lobby_footer")
        }
        .disabled(trimmedName.isEmpty)
    }

    private func roomSection(_ state: ListenTogetherUiState, roomCode: String) -> some View {
        Section {
            Button {
                UIPasteboard.general.string = roomCode
                copiedCode = true
            } label: {
                HStack {
                    Text("listen_together_room_code")
                    Spacer(minLength: 8)
                    Text(verbatim: roomCode)
                        .font(Theme.Fonts.headline.monospaced())
                    Image(systemName: copiedCode ? "checkmark" : "doc.on.doc")
                        .foregroundStyle(.secondary)
                        .contentTransition(.symbolEffect(.replace))
                }
            }
            .foregroundStyle(.primary)
            .accessibilityHint(Text(copiedCode ? "copied" : "copy"))
            .sensoryFeedback(.success, trigger: copiedCode) { (_: Bool, copied: Bool) -> Bool in copied }
            .task(id: copiedCode) {
                guard copiedCode else { return }
                try? await Task.sleep(for: .seconds(2))
                copiedCode = false
            }
            statusRows(state)
            if state.isHost {
                Button("end_room", role: .destructive) {
                    confirmsEnd = true
                }
                .confirmationDialog(Text("end_room_confirm_message"), isPresented: $confirmsEnd, titleVisibility: .visible) {
                    Button("end_room", role: .destructive) {
                        ListenTogetherKt.leaveRoom()
                    }
                }
            } else {
                Button("leave_room", role: .destructive) {
                    ListenTogetherKt.leaveRoom()
                }
            }
        } header: {
            Text(roleTitle(isHost: state.isHost))
        }
    }

    /// What is being waited for and what went wrong, when there is either.
    @ViewBuilder
    private func statusRows(_ state: ListenTogetherUiState?) -> some View {
        if let status: String = state?.status {
            HStack(spacing: 10) {
                ProgressView()
                Text(verbatim: status)
                    .foregroundStyle(.secondary)
            }
        }
        if let error: String = state?.error {
            Text(verbatim: error)
                .foregroundStyle(Color.red)
        }
    }

    private func usersSection(_ state: ListenTogetherUiState) -> some View {
        Section {
            ForEach(state.users, id: \.id) { (user: RoomUser) in
                HStack {
                    Text(verbatim: user.name)
                        .foregroundStyle(user.isConnected ? HierarchicalShapeStyle.primary : HierarchicalShapeStyle.secondary)
                    if user.isHost {
                        Text("host_label")
                            .font(Theme.Fonts.footnote)
                            .foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 8)
                    if state.isHost && !user.isSelf {
                        Menu {
                            Button {
                                ListenTogetherKt.transferHost(userId: user.id)
                            } label: {
                                Label("transfer_ownership", systemImage: "crown")
                            }
                            Button(role: .destructive) {
                                ListenTogetherKt.kick(userId: user.id)
                            } label: {
                                DestructiveLabel("kick_user", systemImage: "person.badge.minus")
                            }
                        } label: {
                            Image(systemName: "ellipsis")
                                .frame(width: 36, height: 36)
                                .contentShape(.rect)
                        }
                    }
                }
            }
        } header: {
            Text("connected_users")
        }
    }

    /// Join requests or song suggestions waiting for the host; nothing when there are none.
    @ViewBuilder
    private func requestsSection(
        _ title: LocalizedStringKey,
        requests: [RoomRequest],
        approve: @escaping (String) -> Void,
        reject: @escaping (String) -> Void
    ) -> some View {
        if !requests.isEmpty {
            Section {
                ForEach(requests, id: \.id) { (request: RoomRequest) in
                    HStack {
                        Text(verbatim: request.text)
                        Spacer(minLength: 8)
                        Button("reject", role: .destructive) {
                            reject(request.id)
                        }
                        Button("approve") {
                            approve(request.id)
                        }
                    }
                    // Otherwise a tap anywhere on the row presses both.
                    .buttonStyle(.borderless)
                }
            } header: {
                Text(title)
            }
        }
    }

    private func optionsSection(inRoom: Bool) -> some View {
        Section {
            SettingsCommitField(
                title: "listen_together_server",
                setting: TextSetting.listenTogetherServerUrl,
                isValid: { (url: String) -> Bool in
                    ["ws://", "wss://", "http://", "https://"].contains { (scheme: String) -> Bool in url.hasPrefix(scheme) }
                }
            )
            .keyboardType(.URL)
            .disabled(inRoom)
            SettingsToggle(
                "listen_together_auto_approval_joins",
                detail: "listen_together_auto_approval_joins_desc",
                isOn: settings.binding(BoolSetting.listenTogetherAutoApproveJoins)
            )
            SettingsToggle(
                "listen_together_auto_approval_suggestions",
                detail: "listen_together_auto_approval_suggestions_desc",
                isOn: settings.binding(BoolSetting.listenTogetherAutoApproveSuggestions)
            )
            SettingsToggle(
                "listen_together_sync_volume",
                detail: "listen_together_sync_volume_desc",
                isOn: settings.binding(BoolSetting.listenTogetherSyncVolume)
            )
        } header: {
            Text("settings")
        }
    }

    private func roleTitle(isHost: Bool) -> LocalizedStringKey {
        if isHost {
            return "listen_together_you_are_host"
        }
        return "listen_together_you_are_guest"
    }

    private var trimmedName: String {
        settings.text(TextSetting.listenTogetherUsername).trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private func join() {
        let code: String = joinCode.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        joinCode = ""
        guard !code.isEmpty else { return }
        ListenTogetherKt.joinRoom(code: code, username: trimmedName)
    }
}

// MARK: - Connect

private struct ConnectSettingsPage: View {
    @Environment(AppModel.self) private var app: AppModel
    private let settings: AppSettings = AppSettings.shared
    @State private var removing: ConnectDeviceRow?

    var body: some View {
        let enabled: Bool = settings.isOn(BoolSetting.connectEnabled)
        let devices: [ConnectDeviceRow] = NowPlayingSession.shared.devices
        let linked: [ConnectDeviceRow] = devices.filter { (device: ConnectDeviceRow) -> Bool in device.linked }
        let nearby: [ConnectDeviceRow] = devices.filter { (device: ConnectDeviceRow) -> Bool in !device.linked }
        Form {
            Section {
                SettingsToggle("connect_enable", detail: "connect_enable_desc", isOn: settings.binding(BoolSetting.connectEnabled))
                SettingsCommitField(
                    title: "connect_device_name",
                    setting: TextSetting.connectDeviceName,
                    fallback: UIDevice.current.name,
                    isValid: { (name: String) -> Bool in name.count <= 40 }
                )
            }
            Section {
                SettingsToggle("connect_relay", detail: relayDetail, isOn: settings.binding(BoolSetting.connectRelayEnabled))
                SettingsCommitField(
                    title: "connect_relay_url",
                    setting: TextSetting.connectRelayUrl,
                    isValid: { (url: String) -> Bool in url.isEmpty || url.hasPrefix("wss://") || url.hasPrefix("ws://") }
                )
                .keyboardType(.URL)
            }
            if !linked.isEmpty {
                Section {
                    ForEach(linked, id: \.id) { (device: ConnectDeviceRow) in
                        linkedRow(device, enabled: enabled)
                    }
                } header: {
                    Text("connect_linked_devices")
                }
            }
            if enabled {
                Section {
                    if nearby.isEmpty {
                        Text("connect_no_devices")
                            .foregroundStyle(.secondary)
                    }
                    ForEach(nearby, id: \.id) { (device: ConnectDeviceRow) in
                        HStack {
                            Text(verbatim: device.name)
                            Spacer(minLength: 8)
                            Button("connect_link") {
                                ConnectKt.requestLink(deviceId: device.id)
                            }
                            .buttonStyle(.borderless)
                        }
                    }
                } header: {
                    Text("connect_nearby_devices")
                }
            }
        }
        .navigationTitle("connect_title")
        .navigationBarTitleDisplayMode(.inline)
        .alert(
            Text(verbatim: String(format: String(localized: "connect_remove_title"), removing?.name ?? "")),
            isPresented: Binding<Bool>(
                get: { removing != nil },
                set: { (shown: Bool) in
                    if !shown {
                        removing = nil
                    }
                }
            ),
            presenting: removing
        ) { (device: ConnectDeviceRow) in
            Button("connect_remove", role: .destructive) {
                ConnectKt.unlinkDevice(deviceId: device.id)
            }
            Button("cancel", role: .cancel) {}
        } message: { (_: ConnectDeviceRow) in
            Text("connect_remove_message")
        }
    }

    private func linkedRow(_ device: ConnectDeviceRow, enabled: Bool) -> some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: device.name)
                Text(status(of: device))
                    .font(Theme.Fonts.footnote)
                    .foregroundStyle(.secondary)
            }
            Spacer(minLength: 8)
            if device.needsRelink && enabled {
                Button("connect_link_again") {
                    ConnectKt.requestLink(deviceId: device.id)
                }
                .buttonStyle(.borderless)
            } else {
                Button(role: .destructive) {
                    removing = device
                } label: {
                    Image(systemName: "trash")
                }
                .buttonStyle(.borderless)
                .accessibilityLabel(Text("connect_remove"))
            }
        }
    }

    private func status(of device: ConnectDeviceRow) -> LocalizedStringKey {
        if device.needsRelink {
            return "connect_needs_relink"
        }
        return device.online ? "connect_online" : "connect_offline"
    }

    /// The relay pairs the devices of one YouTube account.
    private var relayDetail: LocalizedStringKey {
        if settings.isOn(BoolSetting.connectRelayEnabled) && app.account == nil {
            return "connect_relay_needs_login"
        }
        return "connect_relay_desc"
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
            Section {
                Toggle(isOn: Binding(get: { PerfMonitor.shared.enabled }, set: { PerfMonitor.shared.enabled = $0 })) {
                    Text(verbatim: "Performance overlay")
                }
                if PerfMonitor.shared.enabled {
                    ForEach(PerfRow.allCases, id: \.self) { (row: PerfRow) in
                        Toggle(isOn: Binding(get: { PerfMonitor.shared.shows(row) }, set: { (shown: Bool) in PerfMonitor.shared.display(row, shown) })) {
                            Text(verbatim: row.title)
                        }
                    }
                }
            } footer: {
                Text(verbatim: "Frame pacing, CPU and heat, and a main-thread profiler whose recording can be shared.")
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
        let info: [String: Any] = Bundle.main.infoDictionary ?? [:]
        let version: String = (info["CFBundleShortVersionString"] as? String) ?? "1.0"
        guard let commit: String = info["MetrolistCommit"] as? String, !commit.isEmpty else { return version }
        return "\(version) (\(commit))"
    }
}
