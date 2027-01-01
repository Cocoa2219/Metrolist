import Shared
import SwiftUI

extension FocusedValues {
    @Entry var appModel: AppModel?
    @Entry var playerModel: PlayerModel?
}

/// The iPad menu bar and the shortcuts a hardware keyboard lists, on Apple Music's keys where it has them.
struct AppCommands: Commands {
    @FocusedValue(\.appModel) private var app: AppModel?
    @FocusedValue(\.playerModel) private var player: PlayerModel?

    var body: some Commands {
        CommandGroup(replacing: .newItem) {
            Button("new_playlist") {
                app?.showNewPlaylist = true
            }
            .keyboardShortcut("n")
            .disabled(app == nil)
        }
        CommandGroup(after: .textEditing) {
            Button("search") {
                app?.showSearch()
            }
            .keyboardShortcut("f")
            .disabled(app == nil)
        }
        CommandGroup(before: .sidebar) {
            nowPlayingButton("lyrics", panel: NowPlayingPanel.lyrics)
            nowPlayingButton("queue", panel: NowPlayingPanel.queue)
        }
        CommandMenu("menu_controls") {
            controls
        }
        CommandMenu("menu_go") {
            tabButton(AppTab.home, key: "1")
            tabButton(AppTab.library, key: "2")
            tabButton(AppTab.search, key: "3")
        }
    }

    @ViewBuilder
    private var controls: some View {
        let hasTrack: Bool = player?.hasTrack == true
        let isGuest: Bool = player?.isGuest == true
        let playTitle: LocalizedStringKey = player?.isPlaying == true ? "pause" : "play"
        Button(playTitle) {
            player?.togglePlayPause()
        }
        // Off while a text field is edited, which would lose its spaces to it.
        .keyboardShortcut(.space, modifiers: [])
        .disabled(!hasTrack || app?.isEditingText != false)
        Button("next") {
            player?.next()
        }
        .keyboardShortcut(.rightArrow)
        .disabled(player?.canSkipForward != true || isGuest)
        Button("previous") {
            player?.previous()
        }
        .keyboardShortcut(.leftArrow)
        .disabled(!hasTrack || isGuest)
        Divider()
        nowPlayingButton("now_playing", panel: NowPlayingPanel.artwork)
            .keyboardShortcut("l")
        Divider()
        Toggle("shuffle", isOn: Binding<Bool>(
            get: { player?.shuffle == true },
            set: { (_: Bool) in player?.toggleShuffle() }
        ))
        .keyboardShortcut("s")
        .disabled(!hasTrack || isGuest)
        Toggle(repeatTitle, isOn: Binding<Bool>(
            get: { player?.repeatMode != nil && player?.repeatMode != RepeatMode.off },
            set: { (_: Bool) in player?.cycleRepeatMode() }
        ))
        .keyboardShortcut("r")
        .disabled(!hasTrack || isGuest)
    }

    /// Repeat cycles off, all, one; the title names the mode once one is on.
    private var repeatTitle: LocalizedStringKey {
        if player?.repeatMode == RepeatMode.all {
            return "repeat_mode_all"
        }
        if player?.repeatMode == RepeatMode.one {
            return "repeat_mode_one"
        }
        return "repeat"
    }

    private func nowPlayingButton(_ title: LocalizedStringKey, panel: NowPlayingPanel) -> some View {
        Button(title) {
            app?.showAccount = false
            app?.openNowPlaying(panel)
        }
        .disabled(app == nil || player?.hasTrack != true)
    }

    private func tabButton(_ tab: AppTab, key: KeyEquivalent) -> some View {
        Button(tab.titleKey) {
            app?.select(tab)
        }
        .keyboardShortcut(key)
        .disabled(app == nil)
    }
}
