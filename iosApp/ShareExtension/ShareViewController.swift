import UIKit
import UniformTypeIdentifiers

/// "Share to Metrolist": hands the shared link or text to the app as `metrolist://open?url=…`, which
/// the app reads as it reads a link pasted into search.
final class ShareViewController: UIViewController {
    private var handled: Bool = false

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        // Opening the app walks the responder chain, which needs this controller on screen.
        guard !handled else { return }
        handled = true
        Task { @MainActor in
            if let text: String = await sharedText(),
               var components: URLComponents = URLComponents(string: "metrolist://open") {
                components.queryItems = [URLQueryItem(name: "url", value: text)]
                if let url: URL = components.url {
                    openApp(url)
                }
            }
            extensionContext?.completeRequest(returningItems: nil, completionHandler: nil)
        }
    }

    /// The first URL shared, else the first text; the app finds the link inside the text.
    private func sharedText() async -> String? {
        let items: [NSExtensionItem] = extensionContext?.inputItems.compactMap { (item: Any) -> NSExtensionItem? in item as? NSExtensionItem } ?? []
        let providers: [NSItemProvider] = items.flatMap { (item: NSExtensionItem) -> [NSItemProvider] in item.attachments ?? [] }
        for provider: NSItemProvider in providers where provider.hasItemConformingToTypeIdentifier(UTType.url.identifier) {
            if let url: URL = try? await provider.loadItem(forTypeIdentifier: UTType.url.identifier, options: nil) as? URL {
                return url.absoluteString
            }
        }
        for provider: NSItemProvider in providers where provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier) {
            if let text: String = try? await provider.loadItem(forTypeIdentifier: UTType.plainText.identifier, options: nil) as? String {
                return text
            }
        }
        return items.first?.attributedContentText?.string
    }

    /// An extension may not open URLs itself; the application object up the responder chain can. Its
    /// open(_:options:completionHandler:) is unavailable to extensions at compile time, so it is called
    /// through the Objective-C runtime.
    private func openApp(_ url: URL) {
        typealias OpenURL = @convention(c) (AnyObject, Selector, NSURL, NSDictionary, (@convention(block) (Bool) -> Void)?) -> Void
        let selector: Selector = NSSelectorFromString("openURL:options:completionHandler:")
        var responder: UIResponder? = self
        while let current: UIResponder = responder {
            if current.responds(to: selector), let method: IMP = current.method(for: selector) {
                let open: OpenURL = unsafeBitCast(method, to: OpenURL.self)
                open(current, selector, url as NSURL, NSDictionary(), nil)
                return
            }
            responder = current.next
        }
    }
}
