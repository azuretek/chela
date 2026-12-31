import Foundation

/// The opt-out issue report, built and scrubbed in ONE place before it leaves,
/// read from `core/spec/issue-report.json` and ported from `core/issue-report.js`.
///
/// The app holds the gateway token, pairing data and message content. A report
/// is an ALLOWLIST of named fields, never a dump, and every free-text field is
/// scrubbed with the spec's redaction rules and capped at the spec's length. The
/// rules are compiled from the spec rather than restated here, so the phone and
/// the desktop scrub with one list; `IssueReportParityTests` proves this port
/// reproduces the golden reports in `core/fixtures/issue-report.json` that the JS
/// reproduces too.
enum IssueReport {
    private struct Spec: Decodable {
        struct Redaction: Decodable {
            let pattern: String
            let flags: String
            let replacement: String
        }
        let collectorEnv: String
        let maxFieldLength: Int
        let maxQueued: Int
        let kinds: [String]
        let stages: [String]
        let channels: [String]
        let allow: [String]
        let freeText: [String]
        let redactions: [Redaction]
    }

    static let decodedKeys: Set<String> = [
        "collectorEnv", "maxFieldLength", "maxQueued", "kinds", "stages", "channels", "allow", "freeText", "redactions",
    ]
    /// The forbidden set is the tests' list of what must never appear, not a rule
    /// the reporter applies: the allowlist is what keeps those out.
    static let ignoredKeys: Set<String> = ["forbiddenExamples"]

    private static let spec: Spec? = try? BundledSpec.load("issue-report", as: Spec.self)

    /// The allowlist. Empty when the spec is not bundled, so nothing is sent.
    static var allow: [String] { spec?.allow ?? [] }
    static var freeText: [String] { spec?.freeText ?? [] }
    static var kinds: [String] { spec?.kinds ?? [] }
    static var maxFieldLength: Int { spec?.maxFieldLength ?? 0 }
    static var maxQueued: Int { spec?.maxQueued ?? 0 }
    static var collectorEnv: String { spec?.collectorEnv ?? "" }

    /// One compiled rule. An `NSRegularExpression` is immutable once made, which
    /// is what the unchecked conformance asserts.
    private struct Rule: @unchecked Sendable {
        let expression: NSRegularExpression
        let template: String
    }

    /// The redaction rules, compiled once, in the spec's order. A rule ICU cannot
    /// compile is a failed test rather than a silently skipped rule: the parity
    /// test counts them against the spec.
    private static let redactions: [Rule] = (spec?.redactions ?? []).compactMap { rule in
        let options: NSRegularExpression.Options = rule.flags.contains("i") ? [.caseInsensitive] : []
        guard let expression = try? NSRegularExpression(pattern: rule.pattern, options: options) else { return nil }
        return Rule(expression: expression, template: NSRegularExpression.escapedTemplate(for: rule.replacement))
    }

    /// Whether every rule the spec lists compiled here.
    static var everyRuleCompiled: Bool { redactions.count == (spec?.redactions.count ?? -1) }

    /// Scrub one free-text value, then cap it. The cap counts UTF-16 units, as
    /// the JS `slice` does, so both clients cut a value at the same place.
    static func scrub(_ value: String, max: Int? = nil) -> String {
        var text = value
        for rule in redactions {
            let range = NSRange(text.startIndex..., in: text)
            text = rule.expression.stringByReplacingMatches(in: text, options: [], range: range, withTemplate: rule.template)
        }
        let limit = max ?? maxFieldLength
        let units = text as NSString
        return units.length > limit ? units.substring(to: limit) : text
    }

    /// The report to send: only the allowed fields, free text scrubbed. A value
    /// that is not a string is not free text and passes as it is.
    static func buildReport(_ facts: [String: Any]) -> [String: Any] {
        var report: [String: Any] = [:]
        for field in allow {
            guard let value = facts[field], !(value is NSNull) else { continue }
            if freeText.contains(field), let text = value as? String {
                report[field] = scrub(text)
            } else {
                report[field] = value
            }
        }
        return report
    }
}

/// The phone's half of the reporter: the installId, the bounded queue, the
/// transport and the crash hooks. What a report may carry is `IssueReport`'s.
///
/// The same shape as the desktop's (`desktop/src/issue-reporter.js`): reporting
/// is on unless the reader turned it off, the collector is named by the
/// environment the app is launched in (unset, which is the default, means every
/// report waits in the queue), the queue holds the spec's bound and drops the
/// oldest, and nothing here throws into the app it reports on.
/// Thread-safe: the queue file is read and written under one lock, and the
/// defaults are thread-safe themselves, which is what the unchecked conformance
/// asserts. A crash handler and a URLSession callback both reach it off the main
/// thread.
final class IssueReporter: @unchecked Sendable {
    static let shared = IssueReporter()

    /// The defaults key a reader's opt-out is stored under, the desktop's config key.
    static let enabledKey = "issueReporting"
    static let installIdKey = "installId"

    private let defaults: UserDefaults
    private let queueURL: URL
    private let environment: [String: String]
    private let session: URLSession
    private let lock = NSLock()

    init(
        defaults: UserDefaults = .standard,
        queueURL: URL = IssueReporter.defaultQueueURL,
        environment: [String: String] = ProcessInfo.processInfo.environment,
        session: URLSession = URLSession(configuration: .ephemeral)
    ) {
        self.defaults = defaults
        self.queueURL = queueURL
        self.environment = environment
        self.session = session
    }

    static var defaultQueueURL: URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        return base.appendingPathComponent("issue-queue.json")
    }

    /// Whether the reader has left reporting on. Default ON (opt-out).
    var enabled: Bool { defaults.object(forKey: Self.enabledKey) as? Bool ?? true }

    private var collector: String? {
        let value = environment[IssueReport.collectorEnv] ?? ""
        return value.isEmpty ? nil : value
    }

    /// A random id made on first use, never derived from the device or the
    /// device identity, and resettable.
    func installId() -> String {
        if let id = defaults.string(forKey: Self.installIdKey), !id.isEmpty { return id }
        let id = UUID().uuidString.lowercased()
        defaults.set(id, forKey: Self.installIdKey)
        return id
    }

    func resetInstallId() {
        defaults.removeObject(forKey: Self.installIdKey)
    }

    /// The ambient facts every report starts from, then the caller's own.
    func facts(_ kind: String, _ extra: [String: Any] = [:], now: Date = Date()) -> [String: Any] {
        let version = Naming.buildVersion
        var facts: [String: Any] = [
            "reportId": UUID().uuidString.lowercased(),
            "installId": installId(),
            "kind": kind,
            "appVersion": version,
            "channel": Self.channel(of: version),
            "platform": "ios",
            "arch": Self.arch,
            "osVersion": Self.osVersion,
            "at": Self.timestamp(now),
        ]
        for (key, value) in extra { facts[key] = value }
        return facts
    }

    /// Build, scrub and either send or queue one report. Never throws.
    func report(_ kind: String, _ extra: [String: Any] = [:]) {
        guard enabled else { return }
        guard let body = Self.encode(IssueReport.buildReport(facts(kind, extra))) else { return }
        guard let collector else {
            enqueue(body)
            return
        }
        post(body, to: collector) { [weak self] ok in
            if !ok { self?.enqueue(body) }
        }
    }

    /// The report for an exception the runtime is about to die of, written to the
    /// queue synchronously because there is no later to send it in.
    func recordCrash(name: String, reason: String?, stack: [String]) {
        guard enabled, let body = Self.encode(IssueReport.buildReport(facts("uncaughtException", [
            "errorName": name,
            "errorMessage": reason ?? "",
            "stack": stack.joined(separator: "\n"),
        ]))) else { return }
        enqueue(body)
    }

    /// Catch an uncaught exception as a report, and send what earlier runs queued.
    func install() {
        NSSetUncaughtExceptionHandler { exception in
            IssueReporter.shared.recordCrash(name: exception.name.rawValue, reason: exception.reason, stack: exception.callStackSymbols)
        }
        flush()
    }

    /// What is waiting to be sent, oldest first.
    func queued() -> [[String: Any]] {
        lock.lock()
        defer { lock.unlock() }
        return readQueue().compactMap { try? JSONSerialization.jsonObject(with: $0) as? [String: Any] }
    }

    /// One report, as the bytes that go on the wire.
    static func encode(_ report: [String: Any]) -> Data? {
        try? JSONSerialization.data(withJSONObject: report, options: [.sortedKeys])
    }

    func enqueue(_ body: Data) {
        lock.lock()
        defer { lock.unlock() }
        var items = readQueue()
        items.append(body)
        let bound = max(IssueReport.maxQueued, 0)
        if items.count > bound { items.removeFirst(items.count - bound) }
        writeQueue(items)
    }

    /// Send everything queued, keeping what still fails.
    func flush(done: (@Sendable () -> Void)? = nil) {
        guard let collector, enabled else { done?(); return }
        lock.lock()
        let items = readQueue()
        lock.unlock()
        guard !items.isEmpty else { done?(); return }
        let group = DispatchGroup()
        let failed = Failed()
        for item in items {
            group.enter()
            post(item, to: collector) { ok in
                if !ok { failed.add(item) }
                group.leave()
            }
        }
        group.notify(queue: .global()) { [weak self] in
            guard let self else { return }
            self.lock.lock()
            self.writeQueue(failed.items)
            self.lock.unlock()
            done?()
        }
    }

    /// The reports a flush could not send, gathered from concurrent callbacks.
    private final class Failed: @unchecked Sendable {
        private let lock = NSLock()
        private var list: [Data] = []
        func add(_ item: Data) { lock.lock(); list.append(item); lock.unlock() }
        var items: [Data] { lock.lock(); defer { lock.unlock() }; return list }
    }

    private func post(_ body: Data, to collector: String, done: @escaping @Sendable (Bool) -> Void) {
        let base = collector.hasSuffix("/") ? String(collector.dropLast()) : collector
        guard let url = URL(string: base + "/report") else { done(false); return }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody = body
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        // No identifying header: the product name alone, rather than the system's
        // default agent, which names the device's OS build.
        request.setValue(Naming.product, forHTTPHeaderField: "User-Agent")
        session.dataTask(with: request) { _, response, error in
            let status = (response as? HTTPURLResponse)?.statusCode ?? 0
            done(error == nil && (200..<300).contains(status))
        }.resume()
    }

    /// The queue file: a JSON array of reports, each kept as the bytes it is sent as.
    private func readQueue() -> [Data] {
        guard let data = try? Data(contentsOf: queueURL),
              let items = try? JSONSerialization.jsonObject(with: data) as? [Any] else { return [] }
        return items.compactMap { try? JSONSerialization.data(withJSONObject: $0, options: [.sortedKeys]) }
    }

    private func writeQueue(_ items: [Data]) {
        let objects = items.compactMap { try? JSONSerialization.jsonObject(with: $0) }
        guard let data = try? JSONSerialization.data(withJSONObject: objects) else { return }
        try? FileManager.default.createDirectory(at: queueURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? data.write(to: queueURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    /// The build's channel, read from its version as the desktop reads its own
    /// (`channelOf` in `core/updates.js`): the prerelease identifier, or stable.
    static func channel(of version: String) -> String {
        let pattern = #"^\d+\.\d+\.\d+-([0-9A-Za-z-]+)"#
        guard let expression = try? NSRegularExpression(pattern: pattern),
              let match = expression.firstMatch(in: version, range: NSRange(version.startIndex..., in: version)),
              let range = Range(match.range(at: 1), in: version) else { return "stable" }
        return String(version[range])
    }

    /// major.minor only, so the OS build does not narrow the phone down.
    static var osVersion: String {
        let version = ProcessInfo.processInfo.operatingSystemVersion
        return "\(version.majorVersion).\(version.minorVersion)"
    }

    static var arch: String {
        #if arch(arm64)
        return "arm64"
        #elseif arch(x86_64)
        return "x64"
        #else
        return "unknown"
        #endif
    }
}

extension IssueReporter {
    /// The JS `toISOString` shape, milliseconds included.
    static func timestamp(_ date: Date) -> String {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return formatter.string(from: date)
    }
}
