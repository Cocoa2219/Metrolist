import Shared
import SwiftUI
import UniformTypeIdentifiers

/// A file handed to `fileExporter`.
struct ExportFile: FileDocument {
    static let backupType: UTType = UTType(filenameExtension: "backup") ?? UTType.data
    static let readableContentTypes: [UTType] = [UTType.data, UTType.m3uPlaylist, backupType]

    let data: Data

    init(data: Data) {
        self.data = data
    }

    init(configuration: ReadConfiguration) throws {
        data = configuration.file.regularFileContents ?? Data()
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }
}

private enum BackupPick {
    case restore
    case playlist
}

/// Backup and restore in Android's file format, and playlist import from M3U and CSV files.
struct BackupSettingsPage: View {
    @State private var includesAccount: Bool = false
    @State private var working: Bool = false
    @State private var backup: ExportFile?
    @State private var exporting: Bool = false
    @State private var pick: BackupPick = BackupPick.restore
    @State private var importing: Bool = false
    @State private var confirmingRestore: Bool = false
    @State private var restartNeeded: Bool = false
    @State private var message: String?
    @State private var imported: PlaylistImport?

    var body: some View {
        Form {
            Section {
                Toggle(isOn: $includesAccount) {
                    Text("backup_include_account")
                }
                Button {
                    createBackup()
                } label: {
                    Label("action_backup", systemImage: "arrow.up.doc")
                }
                Button {
                    open(BackupPick.restore)
                } label: {
                    Label("action_restore", systemImage: "arrow.down.doc")
                }
            } footer: {
                if includesAccount {
                    Text("backup_include_account_warning")
                }
            }
            Section {
                Button {
                    open(BackupPick.playlist)
                } label: {
                    Label("import_playlist", systemImage: "music.note.list")
                }
            }
        }
        .disabled(working)
        .overlay {
            if working {
                ProgressView()
            }
        }
        .navigationTitle("backup_restore")
        .navigationBarTitleDisplayMode(.inline)
        .fileExporter(isPresented: $exporting, document: backup, contentType: ExportFile.backupType, defaultFilename: backupName) { (result: Result<URL, Error>) in
            backup = nil
            switch result {
            case .success:
                message = String(localized: "backup_create_success")
            case .failure:
                message = String(localized: "backup_create_failed")
            }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: allowedTypes) { (result: Result<URL, Error>) in
            picked(result)
        }
        .confirmationDialog(Text("restore_confirm_title"), isPresented: $confirmingRestore, titleVisibility: .visible) {
            Button("restore", role: .destructive) {
                do {
                    try BackupKt.confirmRestore()
                    restartNeeded = true
                } catch {
                    message = String(localized: "restore_failed")
                }
            }
            Button("cancel", role: .cancel) {
                try? BackupKt.discardRestore()
            }
        } message: {
            Text("restore_confirm_message")
        }
        .alert(Text("restart_required"), isPresented: $restartNeeded) {
            // The restore is put in place at the next launch, before the library is opened.
            Button("restart") {
                exit(0)
            }
        } message: {
            Text("restore_relaunch_message")
        }
        .alert(
            Text(verbatim: message ?? ""),
            isPresented: Binding<Bool>(
                get: { message != nil },
                set: { (shown: Bool) in
                    if !shown {
                        message = nil
                    }
                }
            )
        ) {}
        .sheet(
            isPresented: Binding<Bool>(
                get: { imported != nil },
                set: { (shown: Bool) in
                    if !shown {
                        imported = nil
                    }
                }
            )
        ) {
            if let result: PlaylistImport = imported {
                PlaylistImportSheet(result: result)
            }
        }
    }

    private var allowedTypes: [UTType] {
        switch pick {
        case .restore:
            return [UTType.data]
        case .playlist:
            return [UTType.m3uPlaylist, UTType.commaSeparatedText, UTType.plainText]
        }
    }

    private var backupName: String {
        let formatter: DateFormatter = DateFormatter()
        formatter.dateFormat = "yyyyMMddHHmmss"
        formatter.locale = Locale(identifier: "en_US_POSIX")
        return "Metrolist_\(formatter.string(from: Date.now)).backup"
    }

    private func open(_ purpose: BackupPick) {
        pick = purpose
        importing = true
    }

    private func createBackup() {
        working = true
        Task {
            defer {
                working = false
            }
            do {
                let url: URL = URL(fileURLWithPath: try await BackupKt.writeBackup(includeAccount: includesAccount))
                defer {
                    try? FileManager.default.removeItem(at: url.deletingLastPathComponent())
                }
                let data: Data = try Data(contentsOf: url)
                backup = ExportFile(data: data)
                exporting = true
            } catch {
                message = String(localized: "backup_create_failed")
            }
        }
    }

    private func picked(_ result: Result<URL, Error>) {
        guard case .success(let url) = result, let copy: URL = copyOut(url) else {
            message = String(localized: "error_file_read")
            return
        }
        working = true
        Task {
            defer {
                working = false
                try? FileManager.default.removeItem(at: copy)
            }
            switch pick {
            case .restore:
                await stage(copy)
            case .playlist:
                do {
                    let result: PlaylistImport = try await BackupKt.importPlaylist(path: copy.path, name: url.deletingPathExtension().lastPathComponent)
                    if result.matched.isEmpty && result.missed.isEmpty {
                        message = String(localized: "import_error_title")
                    } else {
                        imported = result
                    }
                } catch {
                    message = String(localized: "import_error_title")
                }
            }
        }
    }

    private func stage(_ file: URL) async {
        do {
            switch try await BackupKt.stageRestore(path: file.path) {
            case .ready:
                confirmingRestore = true
            case .incompatible:
                message = String(localized: "restore_database_incompatible")
            case .invalid:
                message = String(localized: "restore_failed")
            }
        } catch {
            message = String(localized: "restore_failed")
        }
    }

    /// A copy outside the picked file's security scope, which the shared code reads later.
    private func copyOut(_ url: URL) -> URL? {
        let scoped: Bool = url.startAccessingSecurityScopedResource()
        defer {
            if scoped {
                url.stopAccessingSecurityScopedResource()
            }
        }
        let copy: URL = FileManager.default.temporaryDirectory.appendingPathComponent("\(UUID().uuidString)-\(url.lastPathComponent)")
        do {
            try FileManager.default.copyItem(at: url, to: copy)
            return copy
        } catch {
            return nil
        }
    }
}

/// What a playlist import found on YouTube Music and what it did not.
private struct PlaylistImportSheet: View {
    let result: PlaylistImport

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(result.matched, id: \.id) { (item: Item) in
                        VStack(alignment: .leading, spacing: 2) {
                            Text(verbatim: item.title)
                            if let subtitle: String = item.subtitle {
                                Text(verbatim: subtitle)
                                    .font(Theme.Fonts.footnote)
                                    .foregroundStyle(.secondary)
                            }
                        }
                    }
                } header: {
                    Text(verbatim: String(format: String(localized: "playlist_import_found"), "\(result.matched.count)"))
                }
                if !result.missed.isEmpty {
                    Section {
                        ForEach(Array(result.missed.enumerated()), id: \.offset) { (row: (offset: Int, element: String)) in
                            Text(verbatim: row.element)
                                .foregroundStyle(.secondary)
                        }
                    } header: {
                        Text(verbatim: String(format: String(localized: "playlist_import_missed"), "\(result.missed.count)"))
                    }
                }
            }
            .navigationTitle(Text(verbatim: result.playlist?.title ?? String(localized: "imported_playlist")))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("close") {
                        dismiss()
                    }
                }
            }
        }
    }
}
