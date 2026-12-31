import Foundation

/// The phone's half of per-session attention (issue 212).
///
/// The Gateway decides from what the page reports whether an alert reaches this
/// phone at all, and the Control UI draws the in-app banner and the New reply pill.
/// What is left to the app is its own notifications, by the rules
/// `core/fixtures/attention.json` holds for every shell:
///
/// - nothing is shown while the app is in front (rules 1 to 3: the page on screen is
///   the notice, a banner or a pill, and never a system notification);
/// - one thread per session, a new alert replacing the one before it rather than
///   stacking (rule 5);
/// - a session's delivered notifications are removed once that session is viewed,
///   which the page reports with `push.presence.set` (rules 1 and 2), and a report of
///   anything else removes nothing (rules 3 and 4);
/// - approvals and questions are time-sensitive, because they block work (rule 5).
///
/// Pure, and compiled into both the app and the notification service extension,
/// so `AttentionParityTests` holds one copy of the rules against the shared cases.
enum Attention {
    /// The interruption a notice names when it blocks work.
    static let timeSensitive = "time-sensitive"

    /// What an older Gateway, which names no interruption, is time-sensitive for.
    static let blockingCategories: Set<String> = ["approval-requested", "agent-question"]

    /// Whether this phone asks the Gateway for clear notices (`accepts: ["clear"]`).
    ///
    /// On: the push relay delivers a clear as a silent background push, which the app
    /// opens and applies (`AppDelegate`, `SealedClear`). `core/spec/attention.json`
    /// holds the same value, which the shared observer applies to the page's
    /// registration, and `AttentionParityTests` holds the two together.
    static let acceptsClear = true

    /// What the page reported with `push.presence.set`, as the observer posts it.
    struct Report: Equatable, Sendable {
        var visible: Bool
        var sessionKey: String?
        var atLatest: Bool?

        /// The observer's payload, read defensively: it comes from a page this app does not own.
        init?(_ body: Any?) {
            guard let body = body as? [String: Any] else { return nil }
            visible = body["visible"] as? Bool ?? false
            sessionKey = (body["sessionKey"] as? String).flatMap { $0.isEmpty ? nil : $0 }
            atLatest = body["atLatest"] as? Bool
        }

        init(visible: Bool, sessionKey: String?, atLatest: Bool?) {
            self.visible = visible
            self.sessionKey = sessionKey
            self.atLatest = atLatest
        }
    }

    /// One notification already in Notification Center.
    struct Delivered: Equatable, Sendable {
        var id: String
        var thread: String
    }

    /// A notice's thread: the one it names, else its session, else its category.
    static func thread(named: String?, sessionKey: String?, category: String) -> String {
        if let named, !named.isEmpty { return named }
        if let sessionKey, !sessionKey.isEmpty { return sessionKey }
        return category
    }

    /// Whether a notice interrupts as time-sensitive: by the interruption it names,
    /// or, from an older Gateway that names none, by its category.
    static func isTimeSensitive(interruption: String?, category: String) -> Bool {
        if let interruption, !interruption.isEmpty { return interruption == timeSensitive }
        return blockingCategories.contains(category)
    }

    /// Whether an alert arriving now is shown as a system notification.
    static func showsSystemNotification(appInFront: Bool) -> Bool {
        !appInFront
    }

    /// The session a report says is on screen and in front, whose thread is cleared.
    static func viewedThread(_ report: Report?) -> String? {
        guard let report, report.visible else { return nil }
        return report.sessionKey
    }

    /// The delivered notifications a report removes: the viewed session's, and only those.
    static func cleared(_ delivered: [Delivered], by report: Report?) -> [String] {
        guard let thread = viewedThread(report) else { return [] }
        return delivered.filter { $0.thread == thread }.map(\.id)
    }

    /// The delivered notifications a clear notice for `thread` removes: that thread's, and only those.
    static func cleared(_ delivered: [Delivered], byClearOf thread: String) -> [String] {
        delivered.filter { $0.thread == thread }.map(\.id)
    }

    /// The delivered notifications a new alert in `thread` replaces.
    static func replaced(_ delivered: [Delivered], by thread: String, except id: String? = nil) -> [String] {
        delivered.filter { $0.thread == thread && $0.id != id }.map(\.id)
    }
}
