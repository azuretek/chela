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
/// It also reports the gateway's answer, which the page keeps to itself: the page
/// sends the registration with `push.native.register` and drops the reply, so the
/// script watches the page's own socket for that one request and its response and
/// posts `{ type: "outcome" }` here. `Push` records it, and Settings, Notifications
/// shows it (`PushStatus`). The watch reads frames and never changes one, and it
/// composes with the other hooks on `WebSocket.prototype.send`.
///
/// A reply handler rather than a plain message handler, because both hooks
/// answer. The payload is untrusted, so only the known types are read.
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

      var METHOD = "\(registerMethod)";
      if (window.__chelaPushObserver) { return; }
      if (typeof WebSocket === "undefined" || !WebSocket || !WebSocket.prototype) { return; }
      var proto = WebSocket.prototype;
      var send = proto.send;
      if (typeof send !== "function") { return; }
      window.__chelaPushObserver = true;
      function report(res) {
        var error = (res.error && typeof res.error === "object") ? res.error : {};
        var details = (error.details && typeof error.details === "object") ? error.details : {};
        var posted = handler.postMessage({
          type: "outcome",
          ok: res.ok === true,
          code: typeof error.code === "string" ? error.code : null,
          message: typeof error.message === "string" ? error.message : null,
          reason: typeof details.reason === "string" ? details.reason : null
        });
        if (posted && typeof posted.catch === "function") { posted.catch(function () {}); }
      }
      function watch(ws, data) {
        if (typeof data !== "string" || data.indexOf(METHOD) < 0) { return; }
        var frame = JSON.parse(data);
        if (!frame || frame.type !== "req" || frame.method !== METHOD || frame.id === undefined) { return; }
        var id = frame.id;
        var listener = function (event) {
          var res;
          try { res = JSON.parse(event.data); } catch (e) { return; }
          if (!res || res.type !== "res" || res.id !== id) { return; }
          ws.removeEventListener("message", listener);
          report(res);
        };
        ws.addEventListener("message", listener);
      }
      proto.send = function chelaPushSend(data) {
        try { watch(this, data); } catch (e) { /* the page's frame goes out whatever happens here */ }
        return send.apply(this, arguments);
      };
    })();
    """

    /// The gateway method the page registers this device with, and the only request the script watches.
    nonisolated static let registerMethod = "push.native.register"

    func userContentController(
        _ userContentController: WKUserContentController,
        didReceive message: WKScriptMessage
    ) async -> (Any?, String?) {
        let type = (message.body as? [String: Any])?["type"] as? String
        switch type {
        case "registration":
            let registration = await Push.shared.registration()
            if registration != nil, let origin = Self.origin(of: message) {
                Push.shared.handedOver(origin: origin)
            }
            return (registration, nil)
        case "outcome":
            if let body = message.body as? [String: Any], let origin = Self.origin(of: message) {
                Push.shared.answered(origin: origin, outcome: PushStatus.outcome(from: body, at: Date()))
            }
            return (nil, nil)
        case "take-attention-path":
            return (AttentionPath.shared.take(), nil)
        default:
            return (nil, nil)
        }
    }

    /// The gateway page a message came from, as the origin Settings compares with the active gateway.
    private static func origin(of message: WKScriptMessage) -> String? {
        let page = message.frameInfo.securityOrigin
        return PushStatus.origin(scheme: page.protocol, host: page.host, port: page.port)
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
