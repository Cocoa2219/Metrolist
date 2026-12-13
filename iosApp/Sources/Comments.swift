import Shared
import SwiftUI

/// A song's YouTube comments, read only: most popular first, more as the list reaches its end, replies on request.
struct CommentsSheet: View {
    let videoId: String

    @Environment(\.dismiss) private var dismiss: DismissAction
    @State private var comments: [SongComment] = []
    @State private var continuation: String?
    @State private var loaded: Bool = false
    @State private var failed: Bool = false
    @State private var loadingMore: Bool = false
    @State private var moreFailed: Bool = false
    @State private var attempt: Int = 0
    /// The replies shown so far and where they go on, by comment id.
    @State private var replies: [String: [SongComment]] = [:]
    @State private var replyContinuations: [String: String] = [:]
    @State private var loadingReplies: Set<String> = []

    var body: some View {
        NavigationStack {
            content
                .navigationTitle("comments")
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
                }
        }
        .presentationDetents([.medium, .large])
        .task(id: attempt) {
            await loadFirst()
        }
    }

    @ViewBuilder
    private var content: some View {
        if failed {
            ContentUnavailableView {
                Label("comments_load_failed", systemImage: "exclamationmark.bubble")
            } actions: {
                Button("retry") {
                    failed = false
                    attempt += 1
                }
            }
        } else if !loaded {
            ProgressView()
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        } else if comments.isEmpty {
            ContentUnavailableView("no_comments", systemImage: "text.bubble")
        } else {
            List {
                ForEach(comments, id: \.id) { (comment: SongComment) in
                    CommentRow(comment: comment)
                    repliesRows(of: comment)
                }
                if continuation != nil {
                    if moreFailed {
                        Button("retry") {
                            moreFailed = false
                            loadMore()
                        }
                        .frame(maxWidth: .infinity)
                    } else if loadingMore {
                        ProgressView()
                            .frame(maxWidth: .infinity)
                    } else {
                        // A fresh view after every page, so a page that added nothing visible still asks for the next.
                        ProgressView()
                            .frame(maxWidth: .infinity)
                            .onAppear {
                                loadMore()
                            }
                    }
                }
            }
            .listStyle(.plain)
        }
    }

    @ViewBuilder
    private func repliesRows(of comment: SongComment) -> some View {
        if let token: String = comment.repliesToken {
            let shown: [SongComment] = replies[comment.id] ?? []
            ForEach(shown, id: \.id) { (reply: SongComment) in
                CommentRow(comment: reply)
                    .padding(.leading, 44)
            }
            let next: String? = shown.isEmpty ? token : replyContinuations[comment.id]
            if let nextToken: String = next {
                Button {
                    loadReplies(of: comment.id, token: nextToken)
                } label: {
                    HStack(spacing: 8) {
                        Text(verbatim: repliesTitle(of: comment, expanded: !shown.isEmpty))
                        if loadingReplies.contains(comment.id) {
                            ProgressView()
                        }
                    }
                    .font(.subheadline.weight(.semibold))
                }
                .padding(.leading, 44)
            }
        }
    }

    private func repliesTitle(of comment: SongComment, expanded: Bool) -> String {
        guard !expanded, let count: String = comment.replyCount else {
            return String(localized: "show_more")
        }
        return String(format: String(localized: "comment_replies"), count)
    }

    private func loadFirst() async {
        do {
            let page: CommentPage = try await CommentsKt.comments(videoId: videoId)
            comments = page.comments
            continuation = page.continuation
            loaded = true
        } catch {
            failed = true
        }
    }

    private func loadMore() {
        guard let token: String = continuation, !loadingMore else { return }
        loadingMore = true
        Task {
            do {
                let page: CommentPage = try await CommentsKt.moreComments(token: token)
                // A comment can come again on a later page; the list needs each id once.
                let known: Set<String> = Set(comments.map { (comment: SongComment) -> String in comment.id })
                comments += page.comments.filter { (comment: SongComment) -> Bool in !known.contains(comment.id) }
                continuation = page.continuation == token ? nil : page.continuation
            } catch {
                moreFailed = true
            }
            loadingMore = false
        }
    }

    private func loadReplies(of id: String, token: String) {
        guard !loadingReplies.contains(id) else { return }
        loadingReplies.insert(id)
        Task {
            if let page: CommentPage = try? await CommentsKt.moreComments(token: token) {
                replies[id, default: []] += page.comments
                replyContinuations[id] = page.continuation
            }
            loadingReplies.remove(id)
        }
    }
}

private struct CommentRow: View {
    let comment: SongComment

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Artwork(url: comment.avatarUrl, size: 32, circular: true)
            VStack(alignment: .leading, spacing: 4) {
                Text(verbatim: byline)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                Text(verbatim: comment.text)
                    .font(.subheadline)
                if let likes: String = comment.likes {
                    Label {
                        Text(verbatim: likes)
                    } icon: {
                        Image(systemName: "hand.thumbsup")
                    }
                    .font(.caption)
                    .foregroundStyle(.secondary)
                }
            }
        }
        .accessibilityElement(children: .combine)
    }

    private var byline: String {
        [comment.author, comment.published ?? ""]
            .filter { (part: String) -> Bool in !part.isEmpty }
            .joined(separator: " · ")
    }
}
