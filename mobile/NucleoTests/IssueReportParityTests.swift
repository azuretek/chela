import XCTest

@testable import Nucleo

/// Parity with `core/issue-report.js`, proven against the golden reports in
/// `core/fixtures/issue-report.json` that `core/test/issue-report.test.js`
/// reproduces too, and the phone's own reporter.
///
/// What leaves is the whole point: the app holds the gateway token, the gateway
/// address and message content, and a report is the allowlist only, with every
/// free-text field scrubbed by the spec's rules. Both clients compile the same
/// rules from the same file, so this asserts the answers rather than the regexes.
final class IssueReportParityTests: XCTestCase {
    private func fixture() throws -> [String: Any] {
        let url = try Fixtures.fixtures().appendingPathComponent("issue-report.json")
        return try XCTUnwrap(try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
    }

    func testTheBundledSpecIsTheRepositoryFile() throws {
        let repo = try Data(contentsOf: try Fixtures.spec().appendingPathComponent("issue-report.json"))
        let bundled = try XCTUnwrap(Bundle.main.url(forResource: "issue-report", withExtension: "json"))
        XCTAssertEqual(try Data(contentsOf: bundled), repo, "the app carries a different issue-report.json than the repository's")
        XCTAssertTrue(IssueReport.everyRuleCompiled, "a redaction rule the spec lists did not compile here, so it would be skipped")
        XCTAssertFalse(IssueReport.allow.isEmpty, "the allowlist was read from the bundled spec")
    }

    func testEveryCaseIsTheReportTheDesktopBuilds() throws {
        let fixture = try fixture()
        XCTAssertEqual(fixture["maxFieldLength"] as? Int, IssueReport.maxFieldLength)
        let scrubs = try XCTUnwrap(fixture["scrub"] as? [[String: Any]])
        let reports = try XCTUnwrap(fixture["reports"] as? [[String: Any]])
        XCTAssertGreaterThanOrEqual(scrubs.count, 10, "expected scrub cases in core/fixtures/issue-report.json")
        XCTAssertGreaterThanOrEqual(reports.count, 5, "expected report cases in core/fixtures/issue-report.json")
        for c in scrubs {
            let name = c["name"] as? String ?? "?"
            XCTAssertEqual(IssueReport.scrub(try XCTUnwrap(c["input"] as? String)), c["output"] as? String, name)
        }
        for c in reports {
            let name = c["name"] as? String ?? "?"
            let built = IssueReport.buildReport(try XCTUnwrap(c["facts"] as? [String: Any]))
            let expected = try XCTUnwrap(c["report"] as? [String: Any])
            XCTAssertEqual(built as NSDictionary, expected as NSDictionary, name)
            XCTAssertTrue(Set(built.keys).isSubset(of: Set(IssueReport.allow)), name + ": a field outside the allowlist")
        }
    }

    /// The reporter the app runs, with no collector configured, which is the
    /// default: a report waits in the bounded queue, carries the allowlist only,
    /// and a reader who turned reporting off sends nothing at all.
    func testTheReporterQueuesOnlyWhatTheAllowlistNames() throws {
        let suite = "IssueReportParityTests-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let queue = FileManager.default.temporaryDirectory.appendingPathComponent("\(suite).json")
        defer { try? FileManager.default.removeItem(at: queue) }
        let reporter = IssueReporter(defaults: defaults, queueURL: queue, environment: [:])

        let token = "gk_" + String(repeating: "A1b2C3d4E5f6G7h8", count: 4)
        reporter.report("uncaughtException", [
            "errorName": "Error",
            "errorMessage": "connect to https://gateway.example:18789/ with \(token) failed",
            "gatewayUrl": "https://gateway.example:18789/",
            "token": token,
            "messageContent": "the reader wrote this",
        ])
        let queued = reporter.queued()
        XCTAssertEqual(queued.count, 1, "with no collector a report waits in the queue")
        let report = try XCTUnwrap(queued.first)
        XCTAssertTrue(Set(report.keys).isSubset(of: Set(IssueReport.allow)), "a field outside the allowlist was queued: \(report.keys.sorted())")
        let blob = String(data: try JSONSerialization.data(withJSONObject: report), encoding: .utf8) ?? ""
        for leaked in [token, "gateway.example", "the reader wrote this"] {
            XCTAssertFalse(blob.contains(leaked), "the report carries \(leaked)")
        }
        XCTAssertEqual(report["kind"] as? String, "uncaughtException")
        XCTAssertEqual(report["platform"] as? String, "ios")
        XCTAssertEqual(report["installId"] as? String, reporter.installId())
        XCTAssertNotNil(report["at"] as? String)

        defaults.set(false, forKey: IssueReporter.enabledKey)
        reporter.report("bootFailure", ["bootAttempts": 3])
        XCTAssertEqual(reporter.queued().count, 1, "a reader who turned reporting off sends nothing")
        defaults.removeObject(forKey: IssueReporter.enabledKey)

        for _ in 0..<(IssueReport.maxQueued + 5) { reporter.report("rendererGone") }
        XCTAssertEqual(reporter.queued().count, IssueReport.maxQueued, "the queue holds the spec's bound and drops the oldest")
        XCTAssertEqual(reporter.queued().first?["kind"] as? String, "rendererGone", "the oldest report went first")

        let before = reporter.installId()
        reporter.resetInstallId()
        XCTAssertNotEqual(reporter.installId(), before, "a reset severs the thread between reports")
    }
}
