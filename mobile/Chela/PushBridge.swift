import Foundation
import WebKit

/// The page's half of native push: the hooks the Control UI calls on
/// `window.openclawShell`, answered here.
///
/// - `pushRegistration()` resolves with this phone's push token, platform and
///   key (`Push.registration`), or null, and the page registers them with the
///   gateway for its paired device once connected.
/// - `takeAttentionPath()` resolves with the path of a notification the person
///   tapped, once, or null. The page asks when it starts and again on the
///   `openclaw:attention-path` event this app dispatches after a tap, so a tap
///   that launched the app and one that arrived while it ran both open their item.
///
/// A reply handler rather than a plain message handler, because both hooks
/// answer. The payload is untrusted, so only the two known types are answered.
@MainActor
final class PushBridge: NSObject, WKScriptMessageHandlerWithReply {
    nonisolated static let messageName = "chelaPush"

    /// The web view this bridge answers, so a tap can tell its page to look.
    weak var webView: WKWebView?

    /// Installs `window.openclawShell.pushRegistration` and `takeAttentionPath` at
    /// document start, before the Control UI reads them as it boots. Merged into any
    /// shell object already there rather than replacing it.
    nonisolated static let script = """
    (function () {
      var handlers = window.webkit && window.webkit.messageHandlers;
      var handler = handlers && handlers.\(messageName);
      if (!handler) { return; }
      var shell = window.openclawShell || {};
      shell.pushRegistration = function () { return handler.postMessage({ type: "registration" }); };
      shell.takeAttentionPath = function () { return handler.postMessage({ type: "take-attention-path" }); };
      window.openclawShell = shell;
    })();
    """

    func userContentController(
        _ userContentController: WKUserContentController,
        didReceive message: WKScriptMessage
    ) async -> (Any?, String?) {
        let type = (message.body as? [String: Any])?["type"] as? String
        switch type {
        case "registration":
            return (await Push.shared.registration(), nil)
        case "take-attention-path":
            return (AttentionPath.shared.take(), nil)
        default:
            return (nil, nil)
        }
    }
}

/// The path of the notification the person last tapped, held until the page takes it.
@MainActor
final class AttentionPath {
    static let shared = AttentionPath()

    /// The bridge of the page on screen, so a tap can tell it to look now.
    weak var bridge: PushBridge?
    private var pending: String?

    func open(_ path: String?) {
        guard let path, !path.isEmpty else { return }
        pending = path
        bridge?.webView?.evaluateJavaScript("window.dispatchEvent(new Event('openclaw:attention-path'))")
    }

    func take() -> String? {
        defer { pending = nil }
        return pending
    }
}
