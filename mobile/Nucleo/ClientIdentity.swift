import Foundation

/// The client's identity, published to the gateway page so the Control UI can
/// name the client it is running in.
///
/// One script, read from `core/spec/client-identity.json`, which the app
/// bundles: the desktop and Android install the same bytes, so there is no Swift
/// copy of the program. The rule that reads the version and commit out of the
/// build version IS ported, because it runs here with Swift's values, and
/// `ClientIdentityParityTests` proves it against the same golden pairs
/// `core/test/client-identity.test.js` asserts on the JS side.
enum ClientIdentity {
    struct Identity: Encodable, Equatable {
        let client: String
        let commit: String?
        let dirty: Bool
        let product: String
        let version: String

        // Encoded by hand so a missing commit is an explicit null, the shape the
        // desktop publishes, rather than an absent key.
        func encode(to encoder: Encoder) throws {
            var container = encoder.container(keyedBy: CodingKeys.self)
            try container.encode(client, forKey: .client)
            if let commit { try container.encode(commit, forKey: .commit) } else { try container.encodeNil(forKey: .commit) }
            try container.encode(dirty, forKey: .dirty)
            try container.encode(product, forKey: .product)
            try container.encode(version, forKey: .version)
        }

        private enum CodingKeys: String, CodingKey { case client, commit, dirty, product, version }
    }

    private struct Spec: Decodable {
        let global: String
        let script: [String]
        let gatewayRead: [String]
    }

    private static let spec: Spec = loadSpec()

    private static func loadSpec() -> Spec {
        guard let spec = try? BundledSpec.load("client-identity", as: Spec.self),
              !spec.global.isEmpty,
              !spec.script.isEmpty
        else {
            // A build that did not bundle the spec publishes nothing rather than
            // something invented, and ClientIdentityParityTests turns that into a
            // failing build.
            return Spec(global: "", script: [], gatewayRead: [])
        }
        return spec
    }

    static var global: String { spec.global }

    static var source: String { spec.script.joined(separator: "\n") }

    /// The expression evaluated on the gateway page to read its live identity:
    /// it answers a JSON string, or `null`. The same bytes the desktop evaluates.
    static var gatewayRead: String { spec.gatewayRead.joined(separator: "\n") }

    /// The gateway's live identity out of the read's answer, or nil. The same rule
    /// as `parseGatewayIdentity` in `core/client-identity.js`.
    static func parseGateway(_ answer: Any?) -> [String: String]? {
        guard let text = answer as? String,
              let data = text.data(using: .utf8),
              let raw = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        else { return nil }
        var identity: [String: String] = [:]
        for key in ["product", "version", "commit", "openclawVersion"] {
            if let value = raw[key] as? String, !value.isEmpty { identity[key] = value }
        }
        return identity["version"] != nil || identity["openclawVersion"] != nil ? identity : nil
    }

    /// The version a person reads, the commit it names, and whether it was dirty.
    /// The same rule as `splitBuildVersion` in `core/client-identity.js`.
    static func split(_ buildVersion: String) -> (version: String, commit: String?, dirty: Bool) {
        let raw = buildVersion.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let parsed = Version.parse(raw), let prerelease = parsed.prerelease else {
            return (raw, nil, false)
        }
        var ids = prerelease.split(separator: ".", omittingEmptySubsequences: false).map(String.init)
        var dirty = false
        if ids.count > 1, ids.last == "dirty" {
            dirty = true
            ids.removeLast()
        }
        var commit: String?
        if ids.count >= 3, isCount(ids[ids.count - 2]), isCommit(ids[ids.count - 1]) {
            commit = ids.removeLast().lowercased()
        }
        let version = "\(parsed.major).\(parsed.minor).\(parsed.patch)" + (ids.isEmpty ? "" : "-" + ids.joined(separator: "."))
        return (version, commit, dirty)
    }

    static func identity(product: String, client: String, buildVersion: String) -> Identity {
        let parts = split(buildVersion)
        return Identity(client: client, commit: parts.commit, dirty: parts.dirty, product: product, version: parts.version)
    }

    /// This app's own identity.
    static var current: Identity {
        identity(product: Naming.product, client: Naming.mobileToken, buildVersion: Naming.buildVersion)
    }

    /// The app as a push registration names it, `client` in what the page hands
    /// the gateway: its id, product name and version, the commit and the dirty
    /// marker left out. The same rule as `registrationClient` in
    /// `core/client-identity.js`; `core/fixtures/push-registration.json` pins it.
    static func registrationClient(_ identity: Identity = current) -> [String: String] {
        ["id": identity.client, "product": identity.product, "version": identity.version]
    }

    /// The shared script plus the call that hands it this client's identity.
    static func installation(_ identity: Identity = current) -> String {
        guard !source.isEmpty else { return "" }
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        guard let data = try? encoder.encode(identity), let json = String(data: data, encoding: .utf8) else { return "" }
        return source + "(" + json + ");"
    }

    private static func isCount(_ id: String) -> Bool {
        !id.isEmpty && id.allSatisfy { $0.isASCII && $0.isNumber }
    }

    private static func isCommit(_ id: String) -> Bool {
        (7...40).contains(id.count) && id.allSatisfy { $0.isHexDigit && $0.isASCII }
    }
}
