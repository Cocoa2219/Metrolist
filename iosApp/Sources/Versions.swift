import Shared
import SwiftUI

/// The original, covers and other recordings of a song. Tapping one plays it in the song's place; the sheet
/// stays on the song it was opened for, so that versions can be compared.
struct VersionsSheet: View {
    @Environment(\.dismiss) private var dismiss: DismissAction
    @Environment(PlayerModel.self) private var player: PlayerModel
    /// Kept as opened while the player moves on to other versions.
    @State private var track: PlayerTrack
    @State private var versions: SongVersions?
    @State private var failed: Bool = false
    /// Bumped by Retry and by another original.
    @State private var attempt: Int = 0
    @State private var choosing: Bool = false

    init(track: PlayerTrack) {
        _track = State(initialValue: track)
    }

    var body: some View {
        NavigationStack {
            content
                .navigationTitle("versions")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button {
                            dismiss()
                        } label: {
                            Image(systemName: "xmark")
                        }
                        .accessibilityLabel(Text("close"))
                    }
                    ToolbarItem(placement: .primaryAction) {
                        if !player.isGuest {
                            Button {
                                ItemActions.addToQueue(queueable)
                            } label: {
                                Image(systemName: "text.line.last.and.arrowtriangle.forward")
                            }
                            .disabled(queueable.isEmpty)
                            .accessibilityLabel(Text("add_to_queue"))
                        }
                    }
                }
                .navigationDestination(isPresented: $choosing) {
                    OriginalPicker(query: versions?.original?.title ?? track.title) { (item: Item) in
                        choose(item)
                    }
                }
        }
        .presentationDetents([.medium, .large])
        .task(id: attempt) {
            await load()
        }
    }

    /// Everything but the song the sheet was opened for.
    private var queueable: [Item] {
        guard let versions else { return [] }
        let all: [Item] = [versions.original].compactMap { $0 } + versions.covers + versions.others
        return all.filter { (item: Item) -> Bool in item.id != track.id }
    }

    @ViewBuilder
    private var content: some View {
        if failed {
            ContentUnavailableView {
                Label("versions_load_failed", systemImage: "exclamationmark.triangle")
            } actions: {
                Button("retry") {
                    reload()
                }
            }
        } else if let versions {
            List {
                originalSection(versions)
                section("versions_covers", items: versions.covers)
                section("versions_other", items: versions.others)
            }
            .listStyle(.plain)
        } else {
            ProgressView()
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    private func originalSection(_ versions: SongVersions) -> some View {
        Section {
            if let original: Item = versions.original {
                row(original)
            } else {
                Text("versions_original_not_found")
                    .foregroundStyle(.secondary)
            }
            Button("versions_choose_original") {
                choosing = true
            }
            if versions.isChosen {
                Button("versions_detect_original") {
                    choose(nil)
                }
            }
        } header: {
            Text("versions_original")
        } footer: {
            if let original: Item = versions.original, original.id != track.id {
                Text("versions_original_hint")
            }
        }
    }

    @ViewBuilder
    private func section(_ title: LocalizedStringKey, items: [Item]) -> some View {
        if !items.isEmpty {
            Section {
                ForEach(items, id: \.id) { (item: Item) in
                    row(item)
                }
            } header: {
                Text(title)
            }
        }
    }

    private func row(_ item: Item) -> some View {
        Button {
            ItemActions.playVersion(item)
        } label: {
            ItemRow(item: item, showsAccessory: false)
        }
        .buttonStyle(.plain)
    }

    private func load() async {
        do {
            let found: SongVersions = try await VersionsKt.songVersions(track: track)
            if !Task.isCancelled {
                versions = found
            }
        } catch {
            if !Task.isCancelled {
                failed = true
            }
        }
    }

    private func reload() {
        failed = false
        versions = nil
        attempt += 1
    }

    /// nil leaves the original to be found from the title again.
    private func choose(_ original: Item?) {
        choosing = false
        let id: String = track.id
        Task {
            try? await VersionsKt.chooseOriginal(trackId: id, original: original)
            reload()
        }
    }
}

/// A song search whose tapped result becomes the original.
private struct OriginalPicker: View {
    let onPick: (Item) -> Void

    @State private var query: String
    @State private var results: [Item]?
    @State private var failed: Bool = false
    /// Bumped by the keyboard's Search and by Retry.
    @State private var request: Int = 0

    init(query: String, onPick: @escaping (Item) -> Void) {
        self.onPick = onPick
        _query = State(initialValue: query)
    }

    var body: some View {
        Group {
            if failed {
                ContentUnavailableView {
                    Label("versions_load_failed", systemImage: "exclamationmark.triangle")
                } actions: {
                    Button("retry") {
                        request += 1
                    }
                }
            } else if let results {
                if results.isEmpty {
                    ContentUnavailableView("no_results_found", systemImage: "magnifyingglass")
                } else {
                    List(results, id: \.id) { (item: Item) in
                        Button {
                            onPick(item)
                        } label: {
                            ItemRow(item: item, showsAccessory: false)
                        }
                        .buttonStyle(.plain)
                    }
                    .listStyle(.plain)
                }
            } else {
                ProgressView()
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .navigationTitle("versions_choose_original")
        .navigationBarTitleDisplayMode(.inline)
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: Text("search"))
        .onSubmit(of: .search) {
            request += 1
        }
        .task(id: request) {
            await search()
        }
    }

    private func search() async {
        let text: String = query.trimmingCharacters(in: .whitespaces)
        guard !text.isEmpty else { return }
        failed = false
        results = nil
        do {
            let found: [Item] = try await VersionsKt.findOriginals(query: text)
            if !Task.isCancelled {
                results = found
            }
        } catch {
            if !Task.isCancelled {
                failed = true
            }
        }
    }
}
