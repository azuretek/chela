import XCTest

@testable import Nucleo

/// Parity with `core/bootstrap-health.js`, proven against the golden decisions in
/// `core/fixtures/bootstrap-health.json` that `core/test/bootstrap-health.test.js`
/// reproduces too, and the phone's own crash-loop path.
///
/// The decision is the desktop's: the same count, the same threshold read from
/// the same bundled spec, the same verdict on a marker from another build. What
/// the phone substitutes is the remedy. It cannot install a build of its own, so
/// where the desktop rolls back, a crash-looping build here raises the banner that
/// sends the reader to TestFlight, which lists the earlier builds.
final class BootstrapHealthParityTests: XCTestCase {
    private func fixture() throws -> [String: Any] {
        let url = try Fixtures.fixtures().appendingPathComponent("bootstrap-health.json")
        return try XCTUnwrap(try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
    }

    private func cases(_ key: String, in fixture: [String: Any]) throws -> [[String: Any]] {
        let list = try XCTUnwrap(fixture[key] as? [[String: Any]], "core/fixtures/bootstrap-health.json has no \(key) cases")
        // An empty list would make the loop below vacuously green.
        XCTAssertFalse(list.isEmpty, "expected \(key) cases")
        return list
    }

    private func verdict(_ object: Any?) -> BootstrapHealth.Verdict? {
        guard let dict = object as? [String: Any], let attempts = dict["attempts"] as? Int,
              let threshold = dict["threshold"] as? Int, let bad = dict["bad"] as? Bool else { return nil }
        return BootstrapHealth.Verdict(
            attempts: attempts, stage: dict["stage"] as? String, version: dict["version"] as? String,
            threshold: threshold, bad: bad
        )
    }

    func testTheBundledSpecIsTheRepositoryFile() throws {
        let repo = try Data(contentsOf: try Fixtures.spec().appendingPathComponent("bootstrap-health.json"))
        let bundled = try XCTUnwrap(Bundle.main.url(forResource: "bootstrap-health", withExtension: "json"))
        XCTAssertEqual(try Data(contentsOf: bundled), repo, "the app carries a different bootstrap-health.json than the repository's")
        XCTAssertFalse(BootstrapHealth.stages.isEmpty, "the stages were read from the bundled spec")
        XCTAssertLessThan(BootstrapHealth.defaultThreshold, 100, "the threshold was read from the bundled spec")
    }

    func testEveryCaseIsTheDecisionTheDesktopMakes() throws {
        let fixture = try fixture()
        for c in try cases("assess", in: fixture) {
            let name = c["name"] as? String ?? "?"
            let actual = BootstrapHealth.assess(
                BootstrapHealth.Marker(c["marker"]), version: c["version"] as? String, threshold: c["threshold"] as? Int
            )
            XCTAssertEqual(actual, verdict(c["verdict"]), name)
        }
        for c in try cases("beginAttempt", in: fixture) {
            let name = c["name"] as? String ?? "?"
            let actual = BootstrapHealth.beginAttempt(
                BootstrapHealth.Marker(c["previous"]), version: c["version"] as? String,
                stage: c["stage"] as? String, now: try XCTUnwrap(c["now"] as? Double)
            )
            XCTAssertEqual(actual, BootstrapHealth.Marker(c["marker"]), name)
        }
        for c in try cases("reachedStage", in: fixture) {
            let name = c["name"] as? String ?? "?"
            let actual = BootstrapHealth.reachedStage(BootstrapHealth.Marker(c["marker"]), try XCTUnwrap(c["stage"] as? String))
            XCTAssertEqual(actual, BootstrapHealth.Marker(c["result"]), name)
        }
        for c in try cases("banner", in: fixture) {
            let name = c["name"] as? String ?? "?"
            let canRollback = c["canRollback"] as? Bool ?? false
            let actual = (c["reinstallFrom"] as? String).map {
                BootstrapHealth.brokenBuildBanner(verdict(c["verdict"]), canRollback: canRollback, reinstallFrom: $0)
            } ?? BootstrapHealth.brokenBuildBanner(verdict(c["verdict"]), canRollback: canRollback)
            let expected = (c["banner"] as? [String: Any]).map {
                BootstrapHealth.Banner(
                    message: $0["message"] as? String ?? "", detail: $0["detail"] as? String ?? "",
                    attempts: $0["attempts"] as? Int ?? -1, stage: $0["stage"] as? String
                )
            }
            XCTAssertEqual(actual, expected, name)
        }
        for c in try cases("rollbackPlan", in: fixture) {
            let name = c["name"] as? String ?? "?"
            let input = try XCTUnwrap(c["input"] as? [String: Any])
            let suppression = (input["suppression"] as? [String: Any]).map {
                (reason: $0["reason"] as? String ?? "", version: $0["version"] as? String)
            }
            let actual = BootstrapHealth.rollbackPlan(BootstrapHealth.PlanInput(
                version: input["version"] as? String,
                verdict: verdict(input["verdict"]),
                lastKnownGood: (input["lastKnownGood"] as? [String: Any])?["version"] as? String,
                canInstall: input["canInstall"] as? Bool ?? false,
                suppression: suppression,
                auto: input["auto"] as? Bool ?? true
            ))
            let plan = try XCTUnwrap(c["plan"] as? [String: Any])
            let expected = BootstrapHealth.Plan(
                rollBack: plan["rollBack"] as? Bool ?? false, skip: plan["skip"] as? String,
                from: plan["from"] as? String, to: plan["to"] as? String
            )
            XCTAssertEqual(actual, expected, name)
        }
    }

    /// The phone's crash loop, driven through the store the app launches with:
    /// boots that never reach the first view are counted, the launch after the
    /// threshold is judged broken, and what that leads to is TestFlight rather than
    /// a rollback, because this platform cannot install.
    func testACrashLoopingBuildIsSentToTestFlightAndNeverRolledBack() throws {
        let suite = "BootstrapHealthParityTests-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = BootHealthStore(defaults: defaults)
        let version = "1.0.1-dev.139.7d21fe49cd"

        for launch in 1...BootstrapHealth.defaultThreshold {
            let verdict = store.begin(version: version)
            XCTAssertFalse(verdict.bad, "launch \(launch) follows \(launch - 1) unfinished boots, which is not a loop yet")
            XCTAssertNil(store.banner)
            store.reach("window-create")
            // The boot dies here: finished() is never reached.
        }
        let looped = store.begin(version: version)
        XCTAssertTrue(looped.bad, "the launch after \(BootstrapHealth.defaultThreshold) unfinished boots is the loop")
        XCTAssertEqual(looped.attempts, BootstrapHealth.defaultThreshold)
        XCTAssertEqual(looped.stage, "window-create", "the stage it died at is carried")

        let banner = try XCTUnwrap(store.banner, "a crash-looping build says so")
        XCTAssertTrue(banner.detail.hasSuffix("reinstall from TestFlight."), banner.detail)
        XCTAssertFalse(banner.detail.contains("rolled back"), "the phone never offers a rollback it cannot perform")

        let plan = BootstrapHealth.rollbackPlan(BootstrapHealth.PlanInput(
            version: version, verdict: looped, lastKnownGood: "1.0.1-dev.138.0123456789",
            canInstall: UpdatePolicy.policy(platform: "ios", packaged: true).canInstall
        ))
        XCTAssertEqual(plan, BootstrapHealth.Plan(rollBack: false, skip: "cannot-install", from: nil, to: nil))

        // A boot that comes up clears the count, and the next launch is clean.
        store.finished()
        XCTAssertNil(store.marker)
        XCTAssertFalse(store.begin(version: version).bad)

        // A new build starts its own count, whatever the old one left behind.
        for _ in 1...BootstrapHealth.defaultThreshold { store.begin(version: version) }
        XCTAssertFalse(store.begin(version: "1.0.2-dev.1.abcdef0123").bad, "a fresh build is not judged on the last one's loop")
    }
}
