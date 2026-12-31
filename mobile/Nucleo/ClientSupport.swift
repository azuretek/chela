import Foundation
import UIKit
import WebKit

/// Whether this build is older than the gateway it is connected to supports, and the
/// update prompt that says so.
///
/// `core/spec/client-support.json` is bundled rather than mirrored because it holds
/// the page script, which the desktop and Android install as the same bytes. The rule
/// is ported, because it runs here with Swift's values, and `ClientSupportParityTests`
/// proves it against `core/fixtures/client-support.json`, the pairs
/// `core/test/client-support.test.js` asserts on the desktop. The gateway owns every
/// value the prompt shows: the minimum and the link come from its hello, through the
/// Control UI's `__NUCLEO_GATEWAY_IDENTITY__`, so nothing about the gateway is here.
enum ClientSupport {
    struct NoticeWords: Decodable, Equatable, Sendable {
        let id: String
        let tone: String
        let command: String
        let message: String
        let detail: String
        let actionLabel: String
    }

    struct Spec: Decodable, Equatable, Sendable {
        let event: String
        let messageName: String
        let fallbackHandler: String
        let installedGlobal: String
        let maxText: Int
        let maxLink: Int
        let maxCapabilities: Int
        let unversioned: String
        let links: [String: String]
        let notice: NoticeWords
        let script: [String]
    }

    /// The keys `Spec` decodes, which `BundledSpecTests` holds against the file.
    static let decodedKeys: Set<String> = [
        "event", "messageName", "fallbackHandler", "installedGlobal", "maxText", "maxLink",
        "maxCapabilities", "unversioned", "links", "notice", "script",
    ]
    static let ignoredKeys: Set<String> = []

    /// The bundled spec, or nil for a build that did not copy it, which then installs no
    /// script and so never prompts; the parity tests turn that into a failing build.
    static let bundled: Spec? = try? BundledSpec.load("client-support", as: Spec.self)

    /// The platform name the spec's `links` is keyed by.
    static let platform = "ios"

    /// The gateway's entry for this app, as the rule reads it.
    struct Support: Equatable, Sendable {
        let id: String
        let minVersion: String
        let capabilities: [String]
        let installUrl: String
        let releasesUrl: String
    }

    /// The decision: the notice to raise and the link its button opens.
    struct Prompt: Equatable, Sendable {
        let id: String
        let url: String
        let tone: String
        let message: String
        let detail: String
        let label: String
        let command: String

        var raise: NoticeRaise {
            NoticeRaise(tone: tone, message: message, detail: detail, dismissible: true,
                        action: NoticeAction(label: label, command: command))
        }
    }

    /// A string within `max` UTF-16 units, the unit the page script and the desktop count in.
    private static func text(_ value: Any?, max: Int) -> String? {
        guard let value = value as? String, !value.isEmpty, value.utf16.count <= max else { return nil }
        return value
    }

    /// The link as sent, when it is an https URL within the bound.
    private static func https(_ value: Any?, spec: Spec) -> String? {
        guard let raw = text(value, max: spec.maxLink),
              let parts = URLComponents(string: raw), parts.scheme?.lowercased() == "https",
              let host = parts.host, !host.isEmpty
        else { return nil }
        return raw
    }

    /// What the page script posted, read defensively because it comes from a page this
    /// app does not own: the entry, or nil for an absent, partial or malformed one. The
    /// same rule as `readSupport` in `core/client-support.js`.
    static func read(_ body: Any?, spec: Spec) -> Support? {
        guard let body = body as? [String: Any], body["type"] as? String == "support",
              let s = body["support"] as? [String: Any],
              let id = text(s["id"], max: spec.maxText),
              let minVersion = text(s["minVersion"], max: spec.maxText), Version.parse(minVersion) != nil,
              let installUrl = https(s["installUrl"], spec: spec),
              let releasesUrl = https(s["releasesUrl"], spec: spec)
        else { return nil }
        let raw = s["capabilities"] as? [Any] ?? []
        let capabilities = Array(raw.compactMap { text($0, max: spec.maxText) }.prefix(spec.maxCapabilities))
        return Support(id: id, minVersion: minVersion, capabilities: capabilities, installUrl: installUrl, releasesUrl: releasesUrl)
    }

    /// The prompt, or nil when there is nothing to say: no entry, a running version this
    /// app cannot read, a build run from source, or one at or above the minimum. The same
    /// rule as `prompt` in `core/client-support.js`.
    static func prompt(current: String, support: Support?, platform: String, spec: Spec) -> Prompt? {
        guard let support, Version.parse(current) != nil, current != spec.unversioned,
              let order = try? Version.compare(current, support.minVersion), order < 0
        else { return nil }
        let url: String?
        switch spec.links[platform] {
        case "installUrl": url = support.installUrl
        case "releasesUrl": url = support.releasesUrl
        default: url = nil
        }
        guard let url, !url.isEmpty else { return nil }
        let values = ["app": Naming.product + " app", "current": current, "minimum": support.minVersion]
        func fill(_ template: String) -> String {
            values.reduce(template) { $0.replacingOccurrences(of: "{\($1.key)}", with: $1.value) }
        }
        return Prompt(
            id: spec.notice.id, url: url, tone: spec.notice.tone,
            message: fill(spec.notice.message), detail: fill(spec.notice.detail),
            label: spec.notice.actionLabel, command: spec.notice.command
        )
    }
}

/// The page's half: the handler the shared script posts to each time the Control UI
/// publishes the gateway's identity, and the notice it raises or clears.
@MainActor
final class ClientSupportBridge: NSObject, WKScriptMessageHandler {
    static let shared = ClientSupportBridge()

    /// The gateway page, set by `WebView.makeUIView`; weak, so a torn-down page is not kept.
    weak var webView: WKWebView?
    /// The banner the prompt goes on, set by `ContentView`.
    weak var board: NoticeBoard?

    /// The prompt on screen: the link its button opens and the gateway origin that raised it.
    private(set) var shown: (url: URL, origin: String)?

    /// The handler name the script posts to, the script ("" when unbundled), and the
    /// command the notice's button runs.
    static var messageName: String { ClientSupport.bundled?.messageName ?? "" }
    static var script: String { ClientSupport.bundled?.script.joined(separator: "\n") ?? "" }
    static var command: String { ClientSupport.bundled?.notice.command ?? "" }

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        guard message.frameInfo.isMainFrame else { return }
        let page = message.frameInfo.securityOrigin
        guard let origin = PushStatus.origin(scheme: page.protocol, host: page.host, port: page.port),
              let url = webView?.url, PushStatus.origin(of: url) == origin
        else { return }
        apply(message.body, origin: origin, current: ClientIdentity.current.version)
    }

    /// Raise the prompt when this build is older than the gateway at `origin` supports,
    /// and take it down otherwise, so a gateway that sends no entry clears one an
    /// earlier gateway raised.
    func apply(_ body: Any?, origin: String, current: String) {
        guard let spec = ClientSupport.bundled else { return }
        let support = ClientSupport.read(body, spec: spec)
        guard let prompt = ClientSupport.prompt(current: current, support: support, platform: ClientSupport.platform, spec: spec),
              let url = URL(string: prompt.url)
        else {
            forget(unless: nil)
            return
        }
        shown = (url, origin)
        board?.raise(prompt.id, prompt.raise)
    }

    /// Take the prompt down unless it was raised by the gateway at `origin`: another
    /// gateway says its own.
    func forget(unless origin: String?) {
        guard let current = shown else { return }
        if let origin, current.origin == origin { return }
        shown = nil
        if let id = ClientSupport.bundled?.notice.id { board?.clear(id) }
    }

    /// The notice's button: the link the gateway sent, never one of ours.
    func open() {
        guard let url = shown?.url else { return }
        UIApplication.shared.open(url)
    }
}
