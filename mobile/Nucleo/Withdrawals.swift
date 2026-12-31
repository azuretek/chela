import CoreFoundation
import Foundation
import UserNotifications
import WebKit

/// Catching up on withdrawn notifications (`core/spec/attention.json`, withdrawals).
///
/// The Gateway withdrew a notification (read, answered or viewed elsewhere) and the
/// silent push that would have removed it here was dropped, which iOS is free to do
/// with a background push. So when the app comes to the front, when the page's socket
/// connects (once after launch, and after each reconnect), when the page becomes
/// visible and when any push arrives, the app asks the page to call
/// `attention.withdrawals.since` with the cursor stored for the gateway's origin
/// (`WithdrawalsBridge.begin`), one call in flight at a time with one rerun queued.
/// The shared script sends it on the page's own socket, once that socket's connect was
/// answered, and posts each answer here; `CatchUp` removes the delivered
/// notifications whose thread or notice tag was withdrawn and that the Gateway sent no
/// later than the withdrawal, stores the cursor in the app group's defaults and asks
/// again while the page is not complete. An origin that refused the method (an older
/// Gateway) is asked no more until the app is next launched.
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
        let flightMs: Int
        let retryCodes: [String]
        let script: String

        /// The statement evaluated in the page to ask from `cursor` ("" is from the
        /// start), naming `who` the cursor was issued for.
        func statement(_ cursor: String, who: String) -> String {
            "window.\(global) && window.\(global).since(\(Withdrawals.quote(cursor)), \(Withdrawals.quote(who)))"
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

    /// One withdrawal as the rules read it: its thread, its non-empty tags and the
    /// Gateway's time of it (nil when it sent none).
    struct Withdrawal: Equatable, Sendable {
        let thread: String
        let tags: [String]
        var at: Double?
    }

    /// One notification on screen: its identifier, its thread, its notice tag and the
    /// Gateway's time it was sent (nil for one shown before the Gateway sent times).
    struct Delivered: Equatable, Sendable {
        let id: String
        let thread: String?
        let tag: String?
        var at: Double?
    }

    /// A stored cursor and the signed-in who it was issued for ("" for none).
    struct Mark: Equatable, Sendable {
        let cursor: String
        let who: String
    }

    /// What the page's script posted: an answer, or one of the page's own triggers.
    enum Reply: Equatable, Sendable {
        case page(asked: String, who: String, withdrawals: [Withdrawal], cursor: String, complete: Bool)
        case error(asked: String, who: String, code: String?, retry: Bool)
        /// `connected` (the page's socket was answered ok) or `visible`.
        case trigger(String)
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

    /// A Gateway time: a JSON number of milliseconds, and not a boolean or a string.
    static func time(_ value: Any?) -> Double? {
        guard let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() else { return nil }
        let time = number.doubleValue
        return time.isFinite ? time : nil
    }

    private static func withdrawal(_ raw: Any) -> Withdrawal? {
        guard let json = raw as? [String: Any], let thread = json["thread"] as? String else { return nil }
        let tags = ((json["tags"] as? [Any]) ?? []).compactMap { $0 as? String }.filter { !$0.isEmpty }
        if thread.isEmpty && tags.isEmpty { return nil }
        return Withdrawal(thread: thread, tags: tags, at: time(json["at"]))
    }

    /// A shown notification as the rule reads it: the thread `SealedNotice.show` kept
    /// in its `userInfo`, or its thread identifier for one shown before it kept one,
    /// its notice tag, and the Gateway's time it was sent.
    static func delivered(id: String, threadIdentifier: String, userInfo: [AnyHashable: Any]) -> Delivered {
        let kept = (userInfo["thread"] as? String).flatMap { $0.isEmpty ? nil : $0 }
        return Delivered(id: id, thread: kept ?? threadIdentifier, tag: userInfo["tag"] as? String, at: time(userInfo["at"]))
    }

    /// The script's message, read defensively because it comes from a page this app
    /// does not own. A page missing its list, its cursor or its completeness is refused whole.
    static func read(_ body: Any?, retryCodes: Set<String>) -> Reply? {
        guard let body = body as? [String: Any] else { return nil }
        let asked = body["asked"] as? String ?? ""
        let who = body["who"] as? String ?? ""
        switch body["type"] as? String {
        case "page":
            guard let payload = body["payload"] as? [String: Any],
                  let list = payload["withdrawals"] as? [Any],
                  let cursor = payload["cursor"] as? String,
                  let complete = boolean(payload["complete"])
            else { return nil }
            return .page(asked: asked, who: who, withdrawals: list.compactMap(withdrawal), cursor: cursor, complete: complete)
        case "error":
            let code = body["code"] as? String
            return .error(asked: asked, who: who, code: code, retry: code.map(retryCodes.contains) ?? false)
        case "connected":
            return .trigger("connected")
        case "visible":
            return .trigger("visible")
        default:
            return nil
        }
    }

    /// Whether a notification sent at `shown` was sent no later than a withdrawal at
    /// `at`, both Gateway times: one without a time counts as earlier, and a
    /// withdrawal without one bounds nothing. `UNNotification.date` is never read, so
    /// the phone's clock skew cannot remove a newer alert.
    static func notLater(_ shown: Double?, _ at: Double?) -> Bool {
        guard let shown, let at else { return true }
        return shown <= at
    }

    /// The delivered notifications `withdrawals` remove: a withdrawal names its thread
    /// or one of its tags, and it was sent no later than that withdrawal.
    static func withdrawn(_ delivered: [Delivered], _ withdrawals: [Withdrawal]) -> [String] {
        delivered.filter { d in
            withdrawals.contains { w in
                let thread = d.thread.map { !$0.isEmpty && $0 == w.thread } ?? false
                let tag = d.tag.map { !$0.isEmpty && w.tags.contains($0) } ?? false
                return (thread || tag) && notLater(d.at, w.at)
            }
        }.map(\.id)
    }

    /// What one answer does on the `round`th call of a catch-up (0 for the first).
    static func step(_ reply: Reply?, round: Int, maxRounds: Int) -> Step {
        switch reply {
        case .none, .trigger:
            return Step(store: nil, again: nil, stop: false)
        case .error(_, _, _, let retry):
            return Step(store: nil, again: nil, stop: !retry)
        case .page(let asked, _, _, let cursor, let complete):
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

/// The last cursor per gateway origin, and who it was issued for.
@MainActor
protocol CursorStore: AnyObject {
    func mark(for origin: String) -> Withdrawals.Mark?
    func store(_ mark: Withdrawals.Mark, for origin: String)
    func clear(for origin: String)
}

/// The cursors in the defaults of the app group the notification service extension
/// shares (`NucleoAppGroup` in Info.plist): opaque Gateway values, not credentials. One
/// entry per gateway origin, `{ cursor, who }`; a bare cursor an earlier build kept in
/// the app's own defaults is moved here on first read, as issued to no one.
@MainActor
final class DefaultsCursorStore: CursorStore {
    static let key = "chela.withdrawals.cursors"
    private let defaults: UserDefaults
    private let legacy: UserDefaults?

    init(defaults: UserDefaults, legacy: UserDefaults? = nil) {
        self.defaults = defaults
        self.legacy = legacy
    }

    /// The app group's defaults, or the app's own in a build without the group.
    static func shared() -> DefaultsCursorStore {
        let group = (Bundle.main.object(forInfoDictionaryKey: "NucleoAppGroup") as? String).flatMap { $0.isEmpty ? nil : $0 }
        guard let group, let suite = UserDefaults(suiteName: group) else { return DefaultsCursorStore(defaults: .standard) }
        return DefaultsCursorStore(defaults: suite, legacy: .standard)
    }

    private func all() -> [String: Any] {
        if let found = defaults.dictionary(forKey: Self.key) { return found }
        guard let legacy, let old = legacy.dictionary(forKey: Self.key) else { return [:] }
        defaults.set(old, forKey: Self.key)
        legacy.removeObject(forKey: Self.key)
        return old
    }

    func mark(for origin: String) -> Withdrawals.Mark? {
        switch all()[origin] {
        case let cursor as String:
            return Withdrawals.Mark(cursor: cursor, who: "")
        case let entry as [String: Any]:
            guard let cursor = entry["cursor"] as? String else { return nil }
            return Withdrawals.Mark(cursor: cursor, who: entry["who"] as? String ?? "")
        default:
            return nil
        }
    }

    func store(_ mark: Withdrawals.Mark, for origin: String) {
        var next = all()
        next[origin] = ["cursor": mark.cursor, "who": mark.who]
        defaults.set(next, forKey: Self.key)
    }

    func clear(for origin: String) {
        var next = all()
        next[origin] = nil
        defaults.set(next, forKey: Self.key)
    }
}

/// The Notification Center calls a catch-up makes, so a test can stand in for them.
protocol WithdrawalsCenter: Sendable {
    func withdrawable() async -> [Withdrawals.Delivered]
    func remove(_ ids: [String])
}

extension SystemAttentionCenter: WithdrawalsCenter {
    /// What is on screen: each notification's identifier, and the thread, notice tag
    /// and Gateway time `SealedNotice.show` put in its `userInfo`.
    func withdrawable() async -> [Withdrawals.Delivered] {
        await UNUserNotificationCenter.current().deliveredNotifications().map {
            Withdrawals.delivered(
                id: $0.request.identifier,
                threadIdentifier: $0.request.content.threadIdentifier,
                userInfo: $0.request.content.userInfo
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
/// origin refused the method or a call is in flight, in which case one rerun is queued
/// for when it ends (a call in flight longer than `flightMs`, or one the page's
/// reconnect replaced, is counted lost); `receive` applies one answer, stores its
/// cursor once the page is applied, and asks again while there is more. An answer for
/// another signed-in profile than the stored cursor's replaces that cursor, or clears it.
@MainActor
final class CatchUp {
    private struct Flight {
        var round: Int
        var since: Date
        var queued: Bool
    }

    private let spec: Withdrawals.Spec
    private let store: CursorStore
    private let center: any WithdrawalsCenter
    private let ask: @MainActor (String, String, String) -> Void
    private let stopped: StoppedOrigins
    private let now: @MainActor () -> Date
    private var flights: [String: Flight] = [:]

    init(
        spec: Withdrawals.Spec,
        store: CursorStore,
        center: any WithdrawalsCenter,
        stopped: StoppedOrigins = .process,
        now: @escaping @MainActor () -> Date = { Date() },
        ask: @escaping @MainActor (String, String, String) -> Void
    ) {
        self.spec = spec
        self.store = store
        self.center = center
        self.stopped = stopped
        self.now = now
        self.ask = ask
    }

    /// Whether a call is in flight for `origin`.
    func inFlight(_ origin: String) -> Bool { flights[origin] != nil }

    private func start(_ origin: String) {
        let mark = store.mark(for: origin)
        flights[origin] = Flight(round: 0, since: now(), queued: false)
        ask(origin, mark?.cursor ?? "", mark?.who ?? "")
    }

    @discardableResult
    func begin(_ origin: String?) -> Bool {
        guard let origin, !origin.isEmpty, !stopped.contains(origin) else { return false }
        if let flight = flights[origin], now().timeIntervalSince(flight.since) * 1000 < Double(spec.flightMs) {
            flights[origin]?.queued = true
            return false
        }
        start(origin)
        return true
    }

    @discardableResult
    func receive(_ origin: String?, _ reply: Withdrawals.Reply?) async -> [String] {
        guard let origin, !origin.isEmpty, !stopped.contains(origin), let reply else { return [] }
        if case .trigger(let trigger) = reply {
            // A socket that just connected has nothing in flight: whatever was is lost or re-sent.
            if trigger == "connected" { flights[origin] = nil }
            begin(origin)
            return []
        }
        var removed: [String] = []
        if case .page(_, _, let withdrawals, _, _) = reply {
            removed = Withdrawals.withdrawn(await center.withdrawable(), withdrawals)
            if !removed.isEmpty { center.remove(removed) }
        }
        // Read after the await: another answer may have moved the flight meanwhile.
        let flight = flights[origin]
        let round = flight?.round ?? 0
        let next = Withdrawals.step(reply, round: round, maxRounds: spec.maxRounds)
        let who: String
        switch reply {
        case .page(_, let w, _, _, _), .error(_, let w, _, _): who = w
        case .trigger: who = ""
        }
        if let cursor = next.store {
            store.store(Withdrawals.Mark(cursor: cursor, who: who), for: origin)
        } else if let mark = store.mark(for: origin), mark.who != who {
            store.clear(for: origin)
        }
        if next.stop {
            stopped.stop(origin)
            flights[origin] = nil
        } else if let again = next.again {
            flights[origin] = Flight(round: round + 1, since: now(), queued: flight?.queued ?? false)
            ask(origin, again, who)
        } else {
            flights[origin] = nil
            if flight?.queued == true { start(origin) }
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
        CatchUp(spec: spec, store: DefaultsCursorStore.shared(), center: SystemAttentionCenter()) { [weak self] origin, cursor, who in
            self?.evaluate(spec.statement(cursor, who: who), at: origin)
        }
    }

    /// The handler name the script posts to, and the script itself ("" when unbundled).
    static var messageName: String { Withdrawals.bundled?.messageName ?? "chelaWithdrawals" }
    static var script: String { Withdrawals.bundled?.script ?? "" }

    /// Asks the page on screen what was withdrawn since the stored cursor, or queues one
    /// rerun behind a call in flight. The script waits for the page's socket to connect,
    /// so this is safe before it has, and it posts `connected` once it has, which asks
    /// again (`CatchUp.receive`): that is the catch-up once after launch.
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
