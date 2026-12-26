import CoreFoundation
import Foundation
import UserNotifications
import WebKit

/// Catching up on withdrawn notifications (`core/spec/attention.json`, withdrawals).
///
/// The Gateway withdrew a notification (read, answered or viewed elsewhere) and the
/// silent push that would have removed it here was dropped, which iOS is free to do
/// with a background push. So when the app comes to the front, and when any push
/// arrives, the app asks the page to call `attention.withdrawals.since` with the
/// cursor stored for the gateway's origin (`WithdrawalsBridge.begin`). The shared
/// script sends it on the page's own socket, once that socket's connect was answered,
/// and posts each answer here; `CatchUp` removes the delivered notifications whose
/// thread or notice tag was withdrawn, stores the cursor and asks again while the
/// page is not complete. An origin that refused the method (an older Gateway) is
/// asked no more until the app is next launched.
///
/// The rules are plain functions over plain values, the same ones
/// `core/withdrawals.js` runs on the desktop, so `WithdrawalsParityTests` holds them
/// against `core/fixtures/withdrawals.json`.
enum Withdrawals {
    /// The withdrawals half of `core/spec/attention.json`, which the app bundles.
    struct Spec: Decodable, Equatable, Sendable {
        let method: String
        let messageName: String
        let global: String
        let maxRounds: Int
        let replyMs: Int
        let retryCodes: [String]
        let script: String

        /// The statement evaluated in the page to ask from `cursor` ("" is from the start).
        func statement(_ cursor: String) -> String {
            "window.\(global) && window.\(global).since(\(Withdrawals.quote(cursor)))"
        }
    }

    private struct File: Decodable { let withdrawals: Spec }

    /// The spec out of the attention spec's bytes, or nil.
    static func spec(from data: Data) -> Spec? {
        try? JSONDecoder().decode(File.self, from: data).withdrawals
    }

    /// The bundled spec, or nil in a build that did not bundle it, which installs nothing.
    static let bundled: Spec? = {
        guard let url = Bundle.main.url(forResource: "attention", withExtension: "json"),
              let data = try? Data(contentsOf: url)
        else { return nil }
        return spec(from: data)
    }()

    /// One withdrawal as the rules read it: its thread and its non-empty tags.
    struct Withdrawal: Equatable, Sendable {
        let thread: String
        let tags: [String]
    }

    /// One notification on screen: its identifier, its thread and its notice tag.
    struct Delivered: Equatable, Sendable {
        let id: String
        let thread: String?
        let tag: String?
    }

    /// What the page's script posted.
    enum Reply: Equatable, Sendable {
        case page(asked: String, withdrawals: [Withdrawal], cursor: String, complete: Bool)
        case error(asked: String, code: String?, retry: Bool)
    }

    /// What one answer does: the cursor to store, the cursor to ask next, and whether the origin is asked no more.
    struct Step: Equatable, Sendable {
        let store: String?
        let again: String?
        let stop: Bool
    }

    /// A JSON boolean, and not a number that happens to be 0 or 1.
    private static func boolean(_ value: Any?) -> Bool? {
        guard let number = value as? NSNumber, CFGetTypeID(number) == CFBooleanGetTypeID() else { return nil }
        return number.boolValue
    }

    private static func withdrawal(_ raw: Any) -> Withdrawal? {
        guard let json = raw as? [String: Any], let thread = json["thread"] as? String else { return nil }
        let tags = ((json["tags"] as? [Any]) ?? []).compactMap { $0 as? String }.filter { !$0.isEmpty }
        if thread.isEmpty && tags.isEmpty { return nil }
        return Withdrawal(thread: thread, tags: tags)
    }

    /// The script's message, read defensively because it comes from a page this app
    /// does not own. A page missing its list, its cursor or its completeness is refused whole.
    static func read(_ body: Any?, retryCodes: Set<String>) -> Reply? {
        guard let body = body as? [String: Any] else { return nil }
        let asked = body["asked"] as? String ?? ""
        switch body["type"] as? String {
        case "page":
            guard let payload = body["payload"] as? [String: Any],
                  let list = payload["withdrawals"] as? [Any],
                  let cursor = payload["cursor"] as? String,
                  let complete = boolean(payload["complete"])
            else { return nil }
            return .page(asked: asked, withdrawals: list.compactMap(withdrawal), cursor: cursor, complete: complete)
        case "error":
            let code = body["code"] as? String
            return .error(asked: asked, code: code, retry: code.map(retryCodes.contains) ?? false)
        default:
            return nil
        }
    }

    /// The delivered notifications `withdrawals` remove: a withdrawn thread, or one of a withdrawal's tags.
    static func withdrawn(_ delivered: [Delivered], _ withdrawals: [Withdrawal]) -> [String] {
        let threads = Set(withdrawals.map(\.thread).filter { !$0.isEmpty })
        let tags = Set(withdrawals.flatMap(\.tags).filter { !$0.isEmpty })
        return delivered.filter { d in
            if let thread = d.thread, !thread.isEmpty, threads.contains(thread) { return true }
            if let tag = d.tag, !tag.isEmpty, tags.contains(tag) { return true }
            return false
        }.map(\.id)
    }

    /// What one answer does on the `round`th call of a catch-up (0 for the first).
    static func step(_ reply: Reply?, round: Int, maxRounds: Int) -> Step {
        switch reply {
        case .none:
            return Step(store: nil, again: nil, stop: false)
        case .error(_, _, let retry):
            return Step(store: nil, again: nil, stop: !retry)
        case .page(let asked, _, let cursor, let complete):
            let moved = !cursor.isEmpty && cursor != asked
            return Step(store: cursor, again: !complete && moved && round + 1 < maxRounds ? cursor : nil, stop: false)
        }
    }

    /// A string literal, escaped as JavaScript's JSON.stringify escapes it.
    static func quote(_ text: String) -> String {
        var out = "\""
        for scalar in text.unicodeScalars {
            switch scalar {
            case "\"": out += "\\\""
            case "\\": out += "\\\\"
            case "\u{08}": out += "\\b"
            case "\u{0C}": out += "\\f"
            case "\n": out += "\\n"
            case "\r": out += "\\r"
            case "\t": out += "\\t"
            default:
                if scalar.value < 0x20 {
                    out += String(format: "\\u%04x", scalar.value)
                } else {
                    out.unicodeScalars.append(scalar)
                }
            }
        }
        return out + "\""
    }
}

/// The last cursor per gateway origin.
@MainActor
protocol CursorStore: AnyObject {
    func cursor(for origin: String) -> String?
    func store(_ cursor: String, for origin: String)
}

/// The cursors in this app's defaults: opaque Gateway values, not credentials.
@MainActor
final class DefaultsCursorStore: CursorStore {
    private let defaults: UserDefaults
    private let key = "chela.withdrawals.cursors"

    init(defaults: UserDefaults = .standard) { self.defaults = defaults }

    func cursor(for origin: String) -> String? {
        (defaults.dictionary(forKey: key) as? [String: String])?[origin]
    }

    func store(_ cursor: String, for origin: String) {
        var all = (defaults.dictionary(forKey: key) as? [String: String]) ?? [:]
        all[origin] = cursor
        defaults.set(all, forKey: key)
    }
}

/// The Notification Center calls a catch-up makes, so a test can stand in for them.
protocol WithdrawalsCenter: Sendable {
    func withdrawable() async -> [Withdrawals.Delivered]
    func remove(_ ids: [String])
}

extension SystemAttentionCenter: WithdrawalsCenter {
    /// What is on screen: each notification's identifier, its thread and the notice
    /// tag `SealedNotice.show` put in its `userInfo`.
    func withdrawable() async -> [Withdrawals.Delivered] {
        await UNUserNotificationCenter.current().deliveredNotifications().map {
            Withdrawals.Delivered(
                id: $0.request.identifier,
                thread: $0.request.content.threadIdentifier,
                tag: $0.request.content.userInfo["tag"] as? String
            )
        }
    }
}

/// The origins that refused the method, for the life of the process.
@MainActor
final class StoppedOrigins {
    static let process = StoppedOrigins()
    private(set) var origins: Set<String> = []

    func stop(_ origin: String) { origins.insert(origin) }
    func contains(_ origin: String) -> Bool { origins.contains(origin) }
}

/// One catch-up per gateway origin: `begin` asks from the stored cursor, unless the
/// origin refused the method; `receive` applies one answer and asks again while
/// there is more.
@MainActor
final class CatchUp {
    private let spec: Withdrawals.Spec
    private let store: CursorStore
    private let center: any WithdrawalsCenter
    private let ask: @MainActor (String, String) -> Void
    private let stopped: StoppedOrigins
    private var rounds: [String: Int] = [:]

    init(
        spec: Withdrawals.Spec,
        store: CursorStore,
        center: any WithdrawalsCenter,
        stopped: StoppedOrigins = .process,
        ask: @escaping @MainActor (String, String) -> Void
    ) {
        self.spec = spec
        self.store = store
        self.center = center
        self.stopped = stopped
        self.ask = ask
    }

    @discardableResult
    func begin(_ origin: String?) -> Bool {
        guard let origin, !origin.isEmpty, !stopped.contains(origin) else { return false }
        rounds[origin] = 0
        ask(origin, store.cursor(for: origin) ?? "")
        return true
    }

    @discardableResult
    func receive(_ origin: String?, _ reply: Withdrawals.Reply?) async -> [String] {
        guard let origin, !origin.isEmpty, !stopped.contains(origin) else { return [] }
        let round = rounds[origin] ?? 0
        let next = Withdrawals.step(reply, round: round, maxRounds: spec.maxRounds)
        var removed: [String] = []
        if case .page(_, let withdrawals, _, _) = reply {
            removed = Withdrawals.withdrawn(await center.withdrawable(), withdrawals)
            if !removed.isEmpty { center.remove(removed) }
        }
        if let cursor = next.store { store.store(cursor, for: origin) }
        if next.stop { stopped.stop(origin) }
        if let again = next.again {
            rounds[origin] = round + 1
            ask(origin, again)
        }
        return removed
    }
}

/// The page's half: the handler the shared script posts each answer to, and the
/// trigger the app's foreground and its pushes call.
@MainActor
final class WithdrawalsBridge: NSObject, WKScriptMessageHandler {
    static let shared = WithdrawalsBridge()

    /// The gateway page, set by `WebView.makeUIView`; weak, so a torn-down page is not kept.
    weak var webView: WKWebView?

    private lazy var catchUp: CatchUp? = Withdrawals.bundled.map { spec in
        CatchUp(spec: spec, store: DefaultsCursorStore(), center: SystemAttentionCenter()) { [weak self] origin, cursor in
            self?.evaluate(spec.statement(cursor), at: origin)
        }
    }

    /// The handler name the script posts to, and the script itself ("" when unbundled).
    static var messageName: String { Withdrawals.bundled?.messageName ?? "chelaWithdrawals" }
    static var script: String { Withdrawals.bundled?.script ?? "" }

    /// Asks the page on screen what was withdrawn since the stored cursor. The script
    /// waits for the page's socket to connect, so this is safe before it has.
    func begin() {
        guard let url = webView?.url, let origin = PushStatus.origin(of: url) else { return }
        catchUp?.begin(origin)
    }

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        guard message.frameInfo.isMainFrame, let spec = Withdrawals.bundled else { return }
        let page = message.frameInfo.securityOrigin
        let origin = PushStatus.origin(scheme: page.protocol, host: page.host, port: page.port)
        let reply = Withdrawals.read(message.body, retryCodes: Set(spec.retryCodes))
        Task { await catchUp?.receive(origin, reply) }
    }

    private func evaluate(_ statement: String, at origin: String) {
        guard let webView, let url = webView.url, PushStatus.origin(of: url) == origin else { return }
        webView.evaluateJavaScript(statement, in: nil, in: .page) { _ in }
    }
}
