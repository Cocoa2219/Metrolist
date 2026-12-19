import Shared
import SwiftUI
import WebKit

/// Google sign-in in a web view with its own store that is never written to disk, then the channel
/// chooser and the first sync. Shown with `AppModel.signIn`.
struct LoginView: View {
    @Environment(AppModel.self) private var app: AppModel
    @State private var model: LoginModel = LoginModel()

    var body: some View {
        NavigationStack {
            ZStack(alignment: .top) {
                LoginWebView(model: model)
                    .ignoresSafeArea(edges: .bottom)
                if model.progress < 1 && model.phase == .page {
                    ProgressView(value: model.progress)
                        .progressViewStyle(.linear)
                        .tint(Theme.accent)
                        .scaleEffect(x: 1, y: 0.5, anchor: .top)
                }
                overlay
            }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(role: .close) {
                        app.showLogin = false
                    }
                    .disabled(model.phase == .signingIn)
                }
                ToolbarItem(placement: .principal) {
                    VStack(spacing: 1) {
                        Text(app.loginSwitchesChannel ? "switch_youtube_channel" : "sign_in")
                            .font(Font.headline)
                        if let host: String = model.host {
                            Label {
                                Text(verbatim: host)
                            } icon: {
                                Image(systemName: "lock.fill")
                            }
                            .labelStyle(.titleAndIcon)
                            .font(Font.caption2)
                            .foregroundStyle(.secondary)
                        }
                    }
                }
            }
            .confirmationDialog(
                "choose_youtube_channel",
                isPresented: Binding(get: { model.chooser != nil }, set: { if !$0 { model.cancelChoice() } }),
                titleVisibility: .visible,
                presenting: model.chooser
            ) { chooser in
                ForEach(Array(chooser.channels.enumerated()), id: \.offset) { _, channel in
                    Button([channel.name, channel.handle].compactMap { $0 }.joined(separator: " · ")) {
                        chooser.pick(channel)
                    }
                }
            } message: { _ in
                Text("choose_youtube_channel_description")
            }
        }
        .interactiveDismissDisabled(model.phase == .signingIn)
        .onAppear {
            model.start(switchingChannel: app.loginSwitchesChannel) { (name: String) in
                app.signedIn(name)
                app.showLogin = false
            }
        }
        // A session being tried out must not outlive a cancelled login.
        // Closed while syncing, the login itself is done.
        .onDisappear {
            model.finish()
            if !model.finished {
                Task { _ = try? await SessionKt.restoreSession() }
            }
        }
    }

    @ViewBuilder
    private var overlay: some View {
        switch model.phase {
        case .opening:
            status("login_opening")
        case .page:
            EmptyView()
        case .signingIn:
            status("login_signing_in")
        case .syncing:
            VStack(spacing: 14) {
                ProgressView()
                    .controlSize(.large)
                Text("login_syncing")
                    .font(Font.headline)
                if !model.syncStep.isEmpty {
                    Text(LocalizedStringKey(model.syncStep))
                        .font(Font.subheadline)
                        .foregroundStyle(.secondary)
                        .contentTransition(.opacity)
                        .animation(.default, value: model.syncStep)
                }
                Button("login_continue_in_background") {
                    model.finish()
                }
                .buttonStyle(.glass)
                .padding(.top, 8)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(Color(uiColor: .systemBackground))
        case .failed(let message):
            ContentUnavailableView {
                Label("login_failed", systemImage: "exclamationmark.triangle")
            } description: {
                Text(verbatim: message)
            } actions: {
                Button("retry") {
                    model.retry()
                }
                .buttonStyle(.glass)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(Color(uiColor: .systemBackground))
        }
    }

    private func status(_ title: LocalizedStringKey) -> some View {
        VStack(spacing: 14) {
            ProgressView()
                .controlSize(.large)
            Text(title)
                .font(Font.headline)
                .foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color(uiColor: .systemBackground))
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

private enum LoginPhase: Equatable {
    /// Until the first page has loaded.
    case opening
    case page
    case signingIn
    case syncing
    case failed(String)
}

/// The web view's navigation delegate and everything the sheet shows about it.
@MainActor
@Observable
private final class LoginModel: NSObject, WKNavigationDelegate {
    var phase: LoginPhase = .opening
    var progress: Double = 0
    var host: String?
    var chooser: ChannelChooser?
    /// A string key naming the step of the first sync; empty between steps.
    var syncStep: String = ""
    /// Set once signed in, whether or not the sync is still running.
    private(set) var finished: Bool = false

    @ObservationIgnored private weak var webView: WKWebView?
    @ObservationIgnored private var observations: [NSKeyValueObservation] = []
    @ObservationIgnored private var switchingChannel: Bool = false
    /// The first load waits for both the web view and `start`, whichever SwiftUI gets to first.
    @ObservationIgnored private var started: Bool = false
    @ObservationIgnored private var loading: Bool = false
    @ObservationIgnored private var onSignedIn: (String) -> Void = { (_: String) in }
    @ObservationIgnored private var signedInName: String?
    @ObservationIgnored private var extracting: Bool = false
    /// Set while the web view switches to a chosen channel; that channel's id wins over the page's.
    @ObservationIgnored private var switchingTo: LoginChannel?

    private static let signInURL: URL = URL(string: "https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fmusic.youtube.com")!
    private static let musicURL: URL = URL(string: "https://music.youtube.com")!

    func start(switchingChannel: Bool, onSignedIn: @escaping (String) -> Void) {
        self.switchingChannel = switchingChannel
        self.onSignedIn = onSignedIn
        started = true
        loadFirstPage()
    }

    private func loadFirstPage() {
        guard started, !loading, let webView else { return }
        loading = true
        Task { await load(webView) }
    }

    func attach(_ webView: WKWebView) {
        self.webView = webView
        webView.navigationDelegate = self
        observations = [
            webView.observe(\.estimatedProgress, options: [.new]) { [weak self] view, _ in
                let value: Double = view.estimatedProgress
                Task { @MainActor in self?.progress = value }
            },
            webView.observe(\.url, options: [.new]) { [weak self] view, _ in
                let value: String? = view.url?.host()
                Task { @MainActor in self?.host = value }
            }
        ]
        loadFirstPage()
    }

    /// Switching channel starts from the stored session, as Android's login does.
    private func load(_ webView: WKWebView) async {
        if switchingChannel, let stored: String = SessionKt.sessionCookie() {
            let store: WKHTTPCookieStore = webView.configuration.websiteDataStore.httpCookieStore
            for pair in stored.split(separator: ";") {
                let parts: [Substring] = pair.split(separator: "=", maxSplits: 1)
                guard parts.count == 2, let cookie: HTTPCookie = HTTPCookie(properties: [
                    .domain: ".youtube.com",
                    .path: "/",
                    .name: parts[0].trimmingCharacters(in: .whitespaces),
                    .value: String(parts[1]),
                    .secure: "TRUE"
                ]) else { continue }
                await store.setCookie(cookie)
            }
            webView.load(URLRequest(url: LoginModel.musicURL))
        } else {
            webView.load(URLRequest(url: LoginModel.signInURL))
        }
    }

    func retry() {
        guard let webView else { return }
        phase = .opening
        Task { await load(webView) }
    }

    /// The chooser went away without a pick (that sets `chooser` to nil first): back to the page.
    func cancelChoice() {
        guard chooser != nil else { return }
        chooser = nil
        phase = .page
    }

    func finish() {
        guard !finished, let name: String = signedInName else { return }
        finished = true
        onSignedIn(name)
    }

    // MARK: WKNavigationDelegate

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        if phase == .opening {
            phase = .page
        }
        // A Google page that needs input (re-auth, account chooser, consent) must not stay hidden.
        if webView.url?.host != "music.youtube.com" && phase == .signingIn && !extracting && chooser == nil {
            phase = .page
        }
        guard webView.url?.host == "music.youtube.com", !extracting, chooser == nil, phase != .syncing else { return }
        extracting = true
        phase = .signingIn
        Task {
            defer { extracting = false }
            guard let session: WebSession = await extractSession(from: webView) else {
                phase = .page
                // The stored session has expired: fall back to the normal Google sign-in.
                if switchingChannel {
                    switchingChannel = false
                    switchingTo = nil
                    webView.load(URLRequest(url: LoginModel.signInURL))
                }
                return
            }
            if let channel: LoginChannel = switchingTo {
                switchingTo = nil
                await complete(session, dataSyncId: channel.dataSyncId ?? session.dataSyncId)
                return
            }
            let channels: [LoginChannel] = (try? await SessionKt.loginChannels(
                cookie: session.cookie,
                visitorData: session.visitorData,
                dataSyncId: session.dataSyncId,
                authUser: session.authUser
            )) ?? []
            guard !channels.isEmpty else {
                await complete(session, dataSyncId: session.dataSyncId)
                return
            }
            chooser = ChannelChooser(channels: channels) { [weak self, weak webView] (channel: LoginChannel) in
                guard let self else { return }
                self.chooser = nil
                self.phase = .signingIn
                if !channel.isCurrent, let link: String = channel.signinUrl, let url: URL = URL(string: link) {
                    self.switchingTo = channel
                    webView?.load(URLRequest(url: url))
                } else {
                    Task { await self.complete(session, dataSyncId: session.dataSyncId) }
                }
            }
        }
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: any Error) {
        failed(error)
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: any Error) {
        failed(error)
    }

    /// Redirects and a page replaced by the next one end in cancelled loads, which are not failures.
    private func failed(_ error: any Error) {
        let error: NSError = error as NSError
        if error.domain == NSURLErrorDomain && error.code == NSURLErrorCancelled { return }
        // WebKitErrorFrameLoadInterruptedByPolicyChange
        if error.domain == "WebKitErrorDomain" && error.code == 102 { return }
        guard phase != .syncing, !extracting else { return }
        phase = .failed(error.localizedDescription)
    }

    private func complete(_ session: WebSession, dataSyncId: String) async {
        let name: String
        do {
            name = try await SessionKt.completeLogin(
                cookie: session.cookie,
                visitorData: session.visitorData,
                dataSyncId: dataSyncId,
                authUser: session.authUser
            )
        } catch {
            phase = .failed(error.localizedDescription)
            return
        }
        signedInName = name
        guard AppSettings.shared.isOn(BoolSetting.ytmSync) else {
            finish()
            return
        }
        phase = .syncing
        let steps: Task<Void, Never> = Task { [weak self] in
            for await step in LibraryActionsKt.fullSyncStep() {
                self?.syncStep = step
            }
        }
        // Unstructured, so that "Continue in background" and closing the sheet leave it running.
        Task { [weak self] in
            let result: ManualSyncResult? = try? await LibraryActionsKt.syncNow()
            steps.cancel()
            self?.finish()
            if result != ManualSyncResult.done && result != ManualSyncResult.skipped {
                NoticeCenter.shared.show(String(localized: "library_sync_failed_notice"), symbol: "exclamationmark.triangle")
            }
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

private struct LoginWebView: UIViewRepresentable {
    let model: LoginModel

    func makeUIView(context: Context) -> WKWebView {
        let configuration: WKWebViewConfiguration = WKWebViewConfiguration()
        // Isolated from every other web view and gone with the sheet; the session itself is kept by the app.
        configuration.websiteDataStore = WKWebsiteDataStore.nonPersistent()
        // YouTube Music turns away a web view's own user agent ("not optimized for this browser");
        // with Safari's product tokens it is served as Safari is.
        configuration.applicationNameForUserAgent = "Version/26.0 Mobile/15E148 Safari/604.1"
        let webView: WKWebView = WKWebView(frame: CGRect.zero, configuration: configuration)
        model.attach(webView)
        return webView
    }

    func updateUIView(_ webView: WKWebView, context: Context) {}
}
