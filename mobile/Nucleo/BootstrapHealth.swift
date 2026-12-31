import Foundation

/// The crash-loop health check, read from `core/spec/bootstrap-health.json` at
/// runtime and ported from `core/bootstrap-health.js`.
///
/// A build that dies before it finishes coming up cannot report anything, so the
/// signal has to survive the crash: a marker is written before the app does any
/// work and cleared once its first view is on screen, and a marker still there on
/// the next launch is a boot that never finished. N in a row is a build that
/// cannot come up rather than a one-off crash. The desktop makes this decision
/// through the JS module; this is the same decision on the same file, and
/// `BootstrapHealthParityTests` proves it reproduces the golden cases in
/// `core/fixtures/bootstrap-health.json` that the JS reproduces too.
///
/// What differs is what a crash loop leads to. The desktop rolls back to the last
/// build that came up. iOS cannot install a build of its own, so `rollbackPlan`
/// answers `cannot-install` here, and the broken-build banner points the reader
/// at TestFlight, which lists a build's earlier versions and is the one place
/// this app installs from.
enum BootstrapHealth {
    private struct Spec: Decodable {
        struct Defaults: Decodable {
            let threshold: Int
        }
        let defaults: Defaults
        let stages: [String]
    }

    static let decodedKeys: Set<String> = ["defaults", "stages"]
    static let ignoredKeys: Set<String> = []

    private static let spec: Spec? = try? BundledSpec.load("bootstrap-health", as: Spec.self)

    /// The count that is a loop. An unbundled spec reads as no stages and a
    /// threshold nothing reaches, so a build that lost the file never judges
    /// itself broken; `BundledSpecTests` fails that build first.
    static var defaultThreshold: Int { spec?.defaults.threshold ?? Int.max }
    static var stages: [String] { spec?.stages ?? [] }

    /// One boot attempt, as stored. `attempts` counts consecutive boots of
    /// `version` that started without a clean finish, this one included.
    struct Marker: Equatable {
        var version: String?
        var attempts: Int
        var stage: String?
        var at: Double?

        /// The marker read from storage or a fixture, or nil when it is not one:
        /// the same test `markerFor` applies, a numeric count or nothing.
        init?(_ object: Any?) {
            guard let dict = object as? [String: Any],
                  let count = dict["attempts"] as? NSNumber,
                  CFGetTypeID(count) != CFBooleanGetTypeID(),
                  count.doubleValue.isFinite else { return nil }
            attempts = count.intValue
            version = dict["version"] as? String
            stage = dict["stage"] as? String
            at = (dict["at"] as? NSNumber)?.doubleValue
        }

        init(version: String?, attempts: Int, stage: String?, at: Double?) {
            self.version = version
            self.attempts = attempts
            self.stage = stage
            self.at = at
        }

        /// The stored form: a property list, so `UserDefaults` holds it as is.
        var object: [String: Any] {
            var out: [String: Any] = ["attempts": attempts]
            if let version { out["version"] = version }
            if let stage { out["stage"] = stage }
            if let at { out["at"] = at }
            return out
        }
    }

    struct Verdict: Equatable {
        let attempts: Int
        let stage: String?
        let version: String?
        let threshold: Int
        let bad: Bool
    }

    struct Banner: Equatable {
        let message: String
        let detail: String
        let attempts: Int
        let stage: String?
    }

    struct Plan: Equatable {
        let rollBack: Bool
        let skip: String?
        let from: String?
        let to: String?
    }

    /// The record for THIS version, or nil if the stored one is another build's.
    private static func marker(for marker: Marker?, version: String?) -> Marker? {
        guard let marker else { return nil }
        if let version, let stored = marker.version, stored != version { return nil }
        return marker
    }

    /// A fresh marker for a boot that is starting now.
    static func beginAttempt(_ previous: Marker?, version: String?, stage: String? = nil, now: Double) -> Marker {
        let prior = marker(for: previous, version: version)
        let first = stages.first
        let named = stage.flatMap { stages.contains($0) ? $0 : nil } ?? first
        return Marker(version: version, attempts: (prior?.attempts ?? 0) + 1, stage: named, at: now)
    }

    /// The marker after a boot reached a later stage; unchanged for a stage the spec does not name.
    static func reachedStage(_ marker: Marker?, _ stage: String) -> Marker? {
        guard var marker, stages.contains(stage) else { return marker }
        marker.stage = stage
        return marker
    }

    /// The verdict on a marker read at launch, before this launch's attempt is written.
    static func assess(_ marker: Marker?, version: String?, threshold: Int? = nil) -> Verdict {
        let limit = threshold.flatMap { $0 > 0 ? $0 : nil } ?? defaultThreshold
        let record = self.marker(for: marker, version: version)
        let attempts = record?.attempts ?? 0
        return Verdict(attempts: attempts, stage: record?.stage, version: record?.version, threshold: limit, bad: attempts >= limit)
    }

    /// The broken-build banner's words, or nil for a build that is not in a loop.
    static func brokenBuildBanner(_ verdict: Verdict?, canRollback: Bool, reinstallFrom: String = "the release page") -> Banner? {
        guard let verdict, verdict.bad else { return nil }
        let place = verdict.stage.map { " while it was still coming up (\($0))" } ?? ""
        let detail = canRollback
            ? "It failed to finish starting \(verdict.attempts) times in a row\(place), so it can be rolled back to the last version that worked."
            : "It failed to finish starting \(verdict.attempts) times in a row\(place). There is no earlier version to roll back to on this install, so reinstall from \(reinstallFrom)."
        return Banner(message: "This version keeps failing to start.", detail: detail, attempts: verdict.attempts, stage: verdict.stage)
    }

    /// What a rollback decision is made from: the running build, its verdict,
    /// the pinned last-known-good, whether the platform can install, the current
    /// update suppression, and whether this is the automatic attempt.
    struct PlanInput {
        var version: String?
        var verdict: Verdict?
        var lastKnownGood: String?
        var canInstall: Bool
        var suppression: (reason: String, version: String?)?
        var auto = true
    }

    /// Whether this launch rolls back, and to what. Every reason not to is a distinct skip.
    static func rollbackPlan(_ input: PlanInput) -> Plan {
        let version = input.version
        guard let verdict = input.verdict, verdict.bad else { return Plan(rollBack: false, skip: "not-bad", from: nil, to: nil) }
        guard input.canInstall else { return Plan(rollBack: false, skip: "cannot-install", from: nil, to: nil) }
        guard let good = input.lastKnownGood else { return Plan(rollBack: false, skip: "no-good", from: nil, to: nil) }
        if good == version { return Plan(rollBack: false, skip: "good-is-current", from: nil, to: nil) }
        if input.auto, let suppression = input.suppression, suppression.reason == "broken", suppression.version == version {
            return Plan(rollBack: false, skip: "already-tried", from: nil, to: nil)
        }
        return Plan(rollBack: true, skip: nil, from: version, to: good)
    }
}

/// The app's own boot marker, in `UserDefaults`.
///
/// The desktop keeps its marker in its config store and clears it when the
/// window's shell has loaded; this keeps it in the defaults, which survive a
/// crash, and clears it once the first view is on screen. Writing is this type's
/// job alone, because only the client knows when a boot genuinely finished; the
/// decision stays `BootstrapHealth`'s. It is used on the main thread, at launch
/// and when the first view appears; the defaults it writes are thread-safe, which
/// is what the unchecked conformance asserts for the one shared instance.
final class BootHealthStore: @unchecked Sendable {
    static let shared = BootHealthStore()

    /// The key the marker is stored under, the desktop's config key.
    static let markerKey = "bootMarker"
    /// Where the phone sends a reader whose build keeps failing to start.
    static let reinstallFrom = "TestFlight"
    /// The broken-build notice, the desktop's id for it.
    static let noticeId = "broken-build"

    private let defaults: UserDefaults
    /// The verdict this launch was born with. Nil until `begin` has run.
    private(set) var verdict: BootstrapHealth.Verdict?

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    var marker: BootstrapHealth.Marker? { BootstrapHealth.Marker(defaults.object(forKey: Self.markerKey)) }

    /// Judge the running build on the marker previous launches left, then write
    /// this launch's attempt. Called first thing at launch, before anything that
    /// could crash the boot.
    @discardableResult
    func begin(version: String, now: Date = Date()) -> BootstrapHealth.Verdict {
        let previous = marker
        let judged = BootstrapHealth.assess(previous, version: version)
        verdict = judged
        if judged.bad {
            NSLog("[claw] bootstrap: %@ failed to come up %d times in a row (last stage %@)", version, judged.attempts, judged.stage ?? "unknown")
        }
        let next = BootstrapHealth.beginAttempt(previous, version: version, now: now.timeIntervalSince1970 * 1000)
        defaults.set(next.object, forKey: Self.markerKey)
        return judged
    }

    /// Record that this boot reached a later stage, so a report can say where it died.
    func reach(_ stage: String) {
        guard let current = marker, let next = BootstrapHealth.reachedStage(current, stage), next != current else { return }
        defaults.set(next.object, forKey: Self.markerKey)
    }

    /// The boot finished cleanly: the marker no longer counts against the next launch.
    func finished() {
        guard defaults.object(forKey: Self.markerKey) != nil else { return }
        defaults.removeObject(forKey: Self.markerKey)
    }

    /// The banner for this launch, or nil. iOS can never roll a build back.
    var banner: BootstrapHealth.Banner? {
        BootstrapHealth.brokenBuildBanner(verdict, canRollback: false, reinstallFrom: Self.reinstallFrom)
    }
}
