import Foundation

/// Reads a pairing code, the gateway's own setup code scanned from a QR code or
/// pasted, into the Control UI address this app loads and the one-time bootstrap
/// token it hands that page. A port of `readPairingCode` in `core/pairing-code.js`.
///
/// The format, the refusals and the copy are `core/spec/pairing-code.json`, which
/// this app bundles and reads at runtime, so the patterns, the scheme map and the
/// words are the spec's own rather than a second copy of them.
/// `PairingCodeParityTests` proves this port against `core/fixtures/pairing-code.json`,
/// the same golden cases `core/test/pairing-code.test.js` runs the shared module
/// against.
///
/// An answer never carries the input back, and a refusal names a reason rather
/// than quoting what was refused, so it can be shown or logged without the
/// credential it was about.
enum PairingCode {
    struct Spec: Decodable {
        let linkPrefix: String
        let maxLength: Int
        let codePattern: String
        let tokenPattern: String
        let schemes: [String: String]
        let reasons: [String: String]
        let copy: Copy
    }

    struct Copy: Decodable {
        let title: String
        let body: String
        let fieldLabel: String
        let fieldPlaceholder: String
        let pair: String
        let scan: String
        let pairing: String
        let errors: [String: String]
        let scanTitle: String
        let scanHint: String
        let cancel: String
    }

    /// What a code reads as.
    enum Reading: Equatable {
        case ok(gatewayUrl: String, bootstrapToken: String, expiresAtMs: Int64?)
        case refused(reason: String)
    }

    /// The bundled spec, read once. A missing or unreadable one is a build fault
    /// (`project.yml` copies it in), so it fails loudly rather than reading every
    /// code as refused.
    static let spec: Spec = {
        do {
            return try BundledSpec.load("pairing-code")
        } catch {
            fatalError("\(error)")
        }
    }()

    /// The page's words for the pairing group, as the host hands them over in its
    /// state, straight from the spec's `copy`.
    static func copyObject() -> [String: Any] {
        guard let url = Bundle.main.url(forResource: "pairing-code", withExtension: "json"),
              let data = try? Data(contentsOf: url),
              let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let copy = object["copy"] as? [String: Any]
        else { return [:] }
        return copy
    }

    /// The message for a refusal, in the spec's words.
    static func message(_ reason: String, spec: Spec = spec) -> String {
        spec.copy.errors[reason] ?? spec.copy.errors["invalid"] ?? reason
    }

    /// Read `input`, judging an expiry against `nowMs`.
    static func read(_ input: String, nowMs: Int64, spec: Spec = spec) -> Reading {
        let invalid = Reading.refused(reason: spec.reasons["invalid"] ?? "invalid")
        let trimmed = input.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty { return .refused(reason: spec.reasons["empty"] ?? "empty") }
        // The shared module measures UTF-16 code units, as JavaScript strings do.
        if trimmed.utf16.count > spec.maxLength { return invalid }
        let code = trimmed.lowercased().hasPrefix(spec.linkPrefix.lowercased())
            ? String(trimmed.dropFirst(spec.linkPrefix.count))
            : trimmed
        guard matches(code, spec.codePattern),
              let text = fromBase64URL(code),
              let data = text.data(using: .utf8),
              let object = try? JSONSerialization.jsonObject(with: data, options: [.fragmentsAllowed]),
              let payload = object as? [String: Any]
        else { return invalid }
        guard let wsUrl = payload["url"] as? String,
              let gatewayUrl = controlUiUrl(wsUrl, spec: spec),
              let token = payload["bootstrapToken"] as? String,
              matches(token, spec.tokenPattern)
        else { return invalid }
        var expiresAtMs: Int64?
        if let raw = payload["expiresAtMs"] {
            // A JSON number that is a whole number, which is what the shared module's
            // Number.isSafeInteger accepts. A Bool is an NSNumber too, so it is
            // refused by type before it can read as 0 or 1.
            guard let number = raw as? NSNumber,
                  CFGetTypeID(number) != CFBooleanGetTypeID(),
                  number.doubleValue.rounded() == number.doubleValue,
                  abs(number.doubleValue) <= 9_007_199_254_740_991
            else { return invalid }
            expiresAtMs = number.int64Value
            if number.int64Value <= nowMs { return .refused(reason: spec.reasons["expired"] ?? "expired") }
        }
        return .ok(gatewayUrl: gatewayUrl, bootstrapToken: token, expiresAtMs: expiresAtMs)
    }

    /// The Control UI address for a gateway WebSocket address: ws or wss only, a
    /// host, no user name or password, and only the scheme changes.
    static func controlUiUrl(_ wsUrl: String, spec: Spec = spec) -> String? {
        guard let components = URLComponents(string: wsUrl),
              let scheme = components.scheme?.lowercased(),
              let mapped = spec.schemes[scheme],
              let host = components.host, !host.isEmpty,
              components.user == nil, components.password == nil
        else { return nil }
        let port = components.port.map { ":\($0)" } ?? ""
        let path = components.percentEncodedPath.isEmpty ? "/" : components.percentEncodedPath
        return "\(mapped)://\(host.lowercased())\(port)\(path)"
    }

    private static func matches(_ text: String, _ pattern: String) -> Bool {
        text.range(of: pattern, options: .regularExpression) != nil
    }

    /// base64url text to a UTF-8 string, or nil when it is not base64url.
    private static func fromBase64URL(_ text: String) -> String? {
        if text.count % 4 == 1 { return nil }
        var standard = text.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        standard += String(repeating: "=", count: (4 - standard.count % 4) % 4)
        guard let data = Data(base64Encoded: standard) else { return nil }
        return String(data: data, encoding: .utf8)
    }
}

/// The bootstrap token from a pairing code, held for its gateway's NEXT load
/// alone. In memory only: never written to the Keychain, the config or a log, and
/// gone once one load has taken it or its expiry has passed.
@MainActor
enum PairingCodeHandoff {
    private static var pending: [String: (token: String, expiresAtMs: Int64?)] = [:]

    static func put(_ gatewayId: String, token: String, expiresAtMs: Int64?) {
        pending[gatewayId] = (token, expiresAtMs)
    }

    static func has(_ gatewayId: String) -> Bool {
        pending[gatewayId] != nil
    }

    static func take(_ gatewayId: String, nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) -> String? {
        guard let held = pending.removeValue(forKey: gatewayId) else { return nil }
        if let expiresAtMs = held.expiresAtMs, expiresAtMs <= nowMs { return nil }
        return held.token
    }
}
