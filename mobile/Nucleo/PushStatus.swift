import Foundation

/// What Settings, Notifications says about push on this device, in plain words.
///
/// Every fact comes from `Push` and `PushBridge`, which already hold them: whether
/// this build has the Firebase config, what iOS answered about notifications,
/// whether a push token has arrived, whether this gateway's page was handed the
/// registration, and what the gateway answered when the page sent it with
/// `push.native.register`. This type only maps those facts to one row, so the
/// rules for push live in one place and the row cannot come to disagree with them.
///
/// The words are composed here rather than in the shared page, the same way a
/// gateway's connection badge is (`ConnectionState.status`): only this client knows
/// what each fact means, and the page renders whatever tone, label and detail it is
/// handed.
struct PushStatus: Equatable {
    /// One of the states the row can be in.
    enum Kind: String, CaseIterable {
        /// The build carries no `GoogleService-Info.plist`, so Firebase never starts.
        case notBuilt
        /// iOS refuses notifications for this app.
        case notAllowed
        /// Notifications are allowed (or not asked yet) and no push token has arrived.
        case waitingForToken
        /// The token is here and the gateway has not answered a registration yet.
        case registering
        /// The gateway answered `push.native.register` with success.
        case registered
        /// The gateway refused the registration.
        case failed
        /// The gateway has native push switched off (`gateway.push.native.relayUrl: null`).
        case switchedOff
    }

    /// What iOS answered about notifications, reduced to what the row needs.
    enum Authorization: Equatable {
        case notAsked
        case allowed
        case denied
    }

    /// The gateway's answer to one `push.native.register`, as the page's socket carried it.
    struct Outcome: Equatable {
        var ok: Bool
        var code: String?
        var message: String?
        /// `error.details.reason`, which the gateway sets when the push relay refused.
        var relayReason: String?
        var at: Date
    }

    /// Everything the row is derived from.
    struct Facts: Equatable {
        var configured: Bool
        var authorization: Authorization
        var hasToken: Bool
        /// The registration was handed to this gateway's page and is waiting for its answer.
        var handedOver: Bool
        /// This gateway's latest answer, if one arrived since the last hand-over.
        var outcome: Outcome?
        /// The key could not be made or read from the Keychain, so nothing was handed over.
        var keyUnavailable: Bool = false
        /// The active gateway's name, for "registered with ...".
        var gatewayName: String?
    }

    /// The command the row's button runs, or nil for no button.
    static let openNotificationSettings = "openNotificationSettings"

    let kind: Kind
    /// `ok`, `warn`, `err` or `muted`, the badge tones the page already draws.
    let tone: String
    let label: String
    let detail: String
    let action: String?

    /// What the row sends the page, in the shape `core/ui/settings.js` reads.
    var payload: [String: Any] {
        [
            "kind": kind.rawValue,
            "tone": tone,
            "label": label,
            "detail": detail,
            "action": action ?? NSNull(),
        ]
    }

    /// The row for these facts. `when` formats the time of a registration.
    static func derive(_ facts: Facts, when: (Date) -> String = PushStatus.defaultWhen) -> PushStatus {
        guard facts.configured else {
            return PushStatus(
                kind: .notBuilt, tone: "muted", label: "Not in this build",
                detail: "This build was made without the Firebase config, so it cannot receive push notifications. A TestFlight build made with it can.",
                action: nil
            )
        }
        if facts.authorization == .denied {
            return PushStatus(
                kind: .notAllowed, tone: "warn", label: "Notifications off",
                detail: "iOS is not allowing Núcleo to show notifications. Turn them on in Settings, then come back here.",
                action: openNotificationSettings
            )
        }
        let named = facts.gatewayName.flatMap { $0.isEmpty ? nil : $0 }
        let gateway = named ?? "this gateway"
        let sentenceStart = named ?? "This gateway"
        if let outcome = facts.outcome {
            if outcome.ok {
                return PushStatus(
                    kind: .registered, tone: "ok", label: "Registered",
                    detail: "Registered with \(gateway) \(when(outcome.at)). It notifies this iPhone while Núcleo is closed or in the background.",
                    action: nil
                )
            }
            if isSwitchedOff(code: outcome.code, message: outcome.message) {
                return PushStatus(
                    kind: .switchedOff, tone: "muted", label: "Off on the gateway",
                    detail: "\(sentenceStart) has native push switched off, so it sends no notifications to phones.",
                    action: nil
                )
            }
            return PushStatus(
                kind: .failed, tone: "err", label: "Registration failed",
                detail: failureReason(code: outcome.code, message: outcome.message, relayReason: outcome.relayReason),
                action: nil
            )
        }
        if facts.keyUnavailable {
            return PushStatus(
                kind: .failed, tone: "err", label: "Registration failed",
                detail: "Núcleo could not keep its push key in the Keychain, so it had nothing to register. Reopening the app tries again.",
                action: nil
            )
        }
        if facts.handedOver {
            return PushStatus(
                kind: .registering, tone: "muted", label: "Registering",
                detail: "Registering this iPhone with \(gateway). The answer appears here.",
                action: nil
            )
        }
        if facts.hasToken {
            return PushStatus(
                kind: .registering, tone: "muted", label: "Registering",
                detail: "This iPhone has its push token, and \(gateway) has not asked for it yet. The gateway's page asks each time it connects; a gateway without native push never does.",
                action: nil
            )
        }
        if facts.authorization == .notAsked {
            return PushStatus(
                kind: .waitingForToken, tone: "muted", label: "Waiting for a push token",
                detail: "Núcleo asks to send notifications the next time it connects to a gateway, and gets a push token once you allow them.",
                action: nil
            )
        }
        return PushStatus(
            kind: .waitingForToken, tone: "muted", label: "Waiting for a push token",
            detail: "Notifications are allowed. Waiting for Apple and Firebase to issue this iPhone's push token, which needs a network connection.",
            action: nil
        )
    }

    /// Whether a refusal is the gateway's push being switched off rather than a failure.
    ///
    /// The gateway answers that case with `UNAVAILABLE` and its own sentence
    /// ("native push is switched off on this Gateway"); a relay failure is
    /// `UNAVAILABLE` too, so the sentence is what tells them apart.
    static func isSwitchedOff(code: String?, message: String?) -> Bool {
        code == "UNAVAILABLE" && (message ?? "").range(of: "switched off", options: .caseInsensitive) != nil
    }

    /// The gateway's refusal, in plain words. Each case is one of the refusals
    /// `push.native.register` makes; anything else is quoted as the gateway said it.
    static func failureReason(code: String?, message: String?, relayReason: String?) -> String {
        let text = (message ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        func says(_ phrase: String) -> Bool { text.range(of: phrase, options: .caseInsensitive) != nil }

        if says("reaches no device") {
            return "The push relay says this iPhone's push token reaches no device. Reopening Núcleo gets a fresh token."
        }
        if says("did not register this device") {
            switch relayReason {
            case "relay-unreachable":
                return "The gateway could not reach the push relay. It tries again the next time Núcleo connects."
            case "relay-refused":
                return "The push relay refused to register this iPhone. It tries again the next time Núcleo connects."
            default:
                return "The push relay did not register this iPhone. It tries again the next time Núcleo connects."
            }
        }
        if says("requires a paired device") {
            return "This connection is not a paired device, so the gateway has nowhere to keep the registration. Pair this iPhone with the gateway."
        }
        if says("authenticated user profile") {
            return "The gateway has roles switched on and this connection is not signed in to a user profile."
        }
        if says("invalid native push registration") {
            return "The gateway refused the token or key this iPhone sent as malformed."
        }
        if says("unknown method") {
            return "This gateway does not offer native push. It needs a version with push.native.register."
        }
        if says("scope") {
            return "This connection is not allowed to register for push. It needs write access to the gateway."
        }
        if !text.isEmpty {
            return "The gateway said: \(text)"
        }
        if let code, !code.isEmpty {
            return "The gateway refused the registration (\(code))."
        }
        return "The gateway refused the registration without a reason."
    }

    /// The observer's `{ type: "outcome" }` payload, read defensively: it comes
    /// from a page this app does not own, so only a field of the expected type counts.
    static func outcome(from body: [String: Any], at: Date) -> Outcome {
        func text(_ key: String) -> String? {
            (body[key] as? String).flatMap { $0.isEmpty ? nil : $0 }
        }
        return Outcome(
            ok: body["ok"] as? Bool ?? false,
            code: text("code"),
            message: text("message"),
            relayReason: text("reason"),
            at: at
        )
    }

    /// "today at 8:41 PM" or "on Dec 22 at 8:41 PM", in the device's own format.
    static func defaultWhen(_ date: Date) -> String {
        let time = date.formatted(date: .omitted, time: .shortened)
        if Calendar.current.isDateInToday(date) { return "today at \(time)" }
        return "on \(date.formatted(.dateTime.month(.abbreviated).day())) at \(time)"
    }

    /// One origin string for a page and for a gateway address, so "this gateway"
    /// means the same thing whichever side it was read from. A default port is
    /// dropped, so `https://host` and `https://host:443` are one gateway.
    static func origin(scheme: String?, host: String?, port: Int?) -> String? {
        guard let scheme = scheme?.lowercased(), let host = host?.lowercased(), !host.isEmpty else { return nil }
        let defaultPort = scheme == "https" ? 443 : (scheme == "http" ? 80 : nil)
        guard let port, port != 0, port != defaultPort else { return "\(scheme)://\(host)" }
        return "\(scheme)://\(host):\(port)"
    }

    static func origin(of url: URL) -> String? {
        origin(scheme: url.scheme, host: url.host(), port: url.port)
    }
}
