import Shared
import SwiftUI

extension AppModel {
    /// A URL the app was opened with. `metrolist://open?url=…` carries a link or shared text (the share
    /// extension, Shortcuts); anything else, a room invitation included, is read as the link itself.
    func openURL(_ url: URL) {
        var text: String = url.absoluteString
        if url.scheme == "metrolist", url.host() == "open",
           let wrapped: String = URLComponents(url: url, resolvingAgainstBaseURL: false)?
               .queryItems?.first(where: { (item: URLQueryItem) -> Bool in item.name == "url" })?.value {
            text = wrapped
        }
        if !openLink(text) {
            linkFailed()
        }
    }

    /// Opens the link in `text`: a song in its card, a room by joining it, anything else on its page.
    /// False when `text` holds no link the app knows.
    @discardableResult
    func openLink(_ text: String) -> Bool {
        guard let target: LinkTarget = LinksKt.parseLink(text: text) else { return false }
        // The sample catalogue cannot show YouTube's pages, and its songs mean nothing in a room.
        guard !sampleMode else {
            linkFailed()
            return true
        }
        let id: String = target.id
        if target.kind == LinkKind.room {
            joinRoom(id)
        } else if target.kind == LinkKind.playlist {
            open(Route.playlist(id))
        } else if target.kind == LinkKind.artist {
            open(Route.artist(id))
        } else if target.kind == LinkKind.album {
            Task {
                if let browseId: String = try? await LinksKt.albumBrowseId(id: id) {
                    open(Route.album(browseId))
                } else {
                    linkFailed()
                }
            }
        } else {
            Task {
                if let song: Item = try? await LinksKt.linkedSong(videoId: id) {
                    showNowPlaying = false
                    if showAccount {
                        showAccount = false
                        // The card is a sibling sheet: presenting it while Account is still closing drops it.
                        try? await Task.sleep(for: .milliseconds(400))
                    }
                    linkedSong = song
                } else {
                    linkFailed()
                }
            }
        }
        return true
    }

    /// As Android does, a blank name joins as "Guest".
    private func joinRoom(_ code: String) {
        let name: String = AppSettings.shared.text(TextSetting.listenTogetherUsername).trimmingCharacters(in: .whitespacesAndNewlines)
        ListenTogetherKt.joinRoom(code: code, username: name.isEmpty ? "Guest" : name)
        NoticeCenter.shared.show(String(format: String(localized: "joining_room"), code), symbol: "person.2")
    }

    private func linkFailed() {
        NoticeCenter.shared.show(String(localized: "link_open_failed"), symbol: "link")
    }
}

/// The card a song link opens: the song, and Play, Play next and Add to queue.
struct LinkedSongSheet: View {
    let item: Item

    @Environment(\.dismiss) private var dismiss: DismissAction

    var body: some View {
        VStack(spacing: 20) {
            ItemRow(item: item, showsAccessory: false)
            HStack(spacing: 12) {
                action("play", symbol: "play.fill") {
                    ItemActions.playSong(item)
                }
                action("play_next", symbol: "text.line.first.and.arrowtriangle.forward") {
                    ItemActions.playNext(item)
                }
                action("add_to_queue", symbol: "text.line.last.and.arrowtriangle.forward") {
                    ItemActions.addToQueue(item)
                }
            }
            .buttonStyle(.glass)
        }
        .padding(24)
        .presentationDetents([.height(220)])
        .presentationDragIndicator(.visible)
    }

    private func action(_ title: LocalizedStringKey, symbol: String, perform: @escaping () -> Void) -> some View {
        Button {
            perform()
            dismiss()
        } label: {
            VStack(spacing: 6) {
                Image(systemName: symbol)
                    .font(Font.title3)
                Text(title)
                    .font(Font.caption)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 6)
        }
    }
}
