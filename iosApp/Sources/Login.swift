import Shared
import SwiftUI
import WebKit

struct LoginView: View {
    let onSignedIn: (String) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var failure: String?
    @State private var chooser: ChannelChooser?

    var body: some View {
        NavigationStack {
            LoginWebView(
                onSignedIn: { name in
                    onSignedIn(name)
                    dismiss()
                },
                onFailure: { message in
                    failure = String(format: String(localized: "login_failed_with_error"), message)
                },
                onChoose: { chooser = $0 }
            )
            .ignoresSafeArea(edges: .bottom)
            .navigationTitle("login")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button {
                        dismiss()
                    } label: {
                        Image(systemName: "xmark")
                    }
                }
            }
            .alert(
                failure ?? "",
                isPresented: Binding(get: { failure != nil }, set: { if !$0 { failure = nil } })
            ) {}
            .confirmationDialog(
                "choose_youtube_channel",
                isPresented: Binding(get: { chooser != nil }, set: { if !$0 { chooser = nil } }),
                titleVisibility: .visible,
                presenting: chooser
            ) { chooser in
                ForEach(Array(chooser.channels.enumerated()), id: \.offset) { _, channel in
                    Button([channel.name, channel.handle].compactMap { $0 }.joined(separator: " · ")) {
                        chooser.pick(channel)
                    }
                }
            } message: { _ in
                Text("choose_youtube_channel_description")
            }
            // A session being tried out must not outlive a cancelled login.
            .onDisappear { Task { _ = try? await SessionKt.restoreSession() } }
        }
    }
}

private struct ChannelChooser {
    let channels: [LoginChannel]
    let pick: (LoginChannel) -> Void
}

private struct WebSession {
    let cookie: String
    let visitorData: String
    let dataSyncId: String
    let authUser: String
}

private struct LoginWebView: UIViewRepresentable {
    let onSignedIn: (String) -> Void
    let onFailure: (String) -> Void
    let onChoose: (ChannelChooser) -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(self)
    }

    func makeUIView(context: Context) -> WKWebView {
        let webView = WKWebView()
        webView.navigationDelegate = context.coordinator
        let url = URL(string: "https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fmusic.youtube.com")!
        webView.load(URLRequest(url: url))
        return webView
    }

    func updateUIView(_ webView: WKWebView, context: Context) {}

    @MainActor
    final class Coordinator: NSObject, WKNavigationDelegate {
        private let parent: LoginWebView
        private var finishing = false
        /// Set while the web view switches to a chosen channel; that channel's id wins over the page's.
        private var switchingTo: LoginChannel?
        /// The page keeps navigating while the chooser is up; don't ask twice.
        private var choosing = false

        init(_ parent: LoginWebView) {
            self.parent = parent
        }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            guard webView.url?.host == "music.youtube.com", !finishing, !choosing else { return }
            finishing = true
            Task {
                defer { finishing = false }
                guard let session = await extractSession(from: webView) else { return }
                if let channel = switchingTo {
                    switchingTo = nil
                    await complete(session, dataSyncId: channel.dataSyncId ?? session.dataSyncId)
                    return
                }
                let channels = (try? await SessionKt.loginChannels(
                    cookie: session.cookie,
                    visitorData: session.visitorData,
                    dataSyncId: session.dataSyncId,
                    authUser: session.authUser
                )) ?? []
                guard !channels.isEmpty else {
                    await complete(session, dataSyncId: session.dataSyncId)
                    return
                }
                choosing = true
                parent.onChoose(ChannelChooser(channels: channels) { [weak self, weak webView] channel in
                    guard let self else { return }
                    self.choosing = false
                    if !channel.isCurrent, let link = channel.signinUrl, let url = URL(string: link) {
                        self.switchingTo = channel
                        webView?.load(URLRequest(url: url))
                    } else {
                        Task { await self.complete(session, dataSyncId: session.dataSyncId) }
                    }
                })
            }
        }

        private func complete(_ session: WebSession, dataSyncId: String) async {
            do {
                let name = try await SessionKt.completeLogin(
                    cookie: session.cookie,
                    visitorData: session.visitorData,
                    dataSyncId: dataSyncId,
                    authUser: session.authUser
                )
                parent.onSignedIn(name)
            } catch {
                parent.onFailure(error.localizedDescription)
            }
        }

        /// The page sets its config a moment after loading, so poll like the Android login does.
        private func extractSession(from webView: WKWebView) async -> WebSession? {
            let script = """
            JSON.stringify(window.yt && window.yt.config_ ? [
              window.yt.config_.VISITOR_DATA || null,
              window.yt.config_.DATASYNC_ID || null,
              String(window.yt.config_.SESSION_INDEX || 0)
            ] : [])
            """
            for _ in 0..<20 {
                let cookies = await webView.configuration.websiteDataStore.httpCookieStore.allCookies().filter { cookie in
                    let domain = cookie.domain.hasPrefix(".") ? String(cookie.domain.dropFirst()) : cookie.domain
                    return "music.youtube.com".hasSuffix(domain)
                }
                let json = (try? await webView.evaluateJavaScript(script)) as? String
                let values = json.flatMap { try? JSONDecoder().decode([String?].self, from: Data($0.utf8)) } ?? []
                if cookies.contains(where: { $0.name == "SAPISID" }),
                   values.count == 3,
                   let visitorData = values[0],
                   !visitorData.isEmpty {
                    return WebSession(
                        cookie: cookies.map { "\($0.name)=\($0.value)" }.joined(separator: "; "),
                        visitorData: visitorData,
                        dataSyncId: values[1] ?? "",
                        authUser: values[2] ?? "0"
                    )
                }
                try? await Task.sleep(for: .milliseconds(500))
            }
            return nil
        }
    }
}

struct AccountMenu: View {
    @Binding var account: String?
    @State private var showLogin = false

    var body: some View {
        Menu {
            if let account {
                Section(account) {
                    Button("action_logout", systemImage: "rectangle.portrait.and.arrow.right", role: .destructive) {
                        Task {
                            try? await SessionKt.logout()
                            // Otherwise the web view would sign straight back in.
                            await WKWebsiteDataStore.default().removeData(
                                ofTypes: WKWebsiteDataStore.allWebsiteDataTypes(),
                                modifiedSince: .distantPast
                            )
                            self.account = nil
                        }
                    }
                }
            } else {
                Button("action_login", systemImage: "person.crop.circle.badge.plus") {
                    showLogin = true
                }
            }
        } label: {
            Image(systemName: account == nil ? "person.crop.circle" : "person.crop.circle.fill")
        }
        .sheet(isPresented: $showLogin) {
            LoginView { name in
                account = name
            }
        }
    }
}
