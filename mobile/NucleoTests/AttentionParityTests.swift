import Foundation
import UserNotifications
import XCTest

@testable import Nucleo

/// The five per-session attention rules on the iPhone (issue 212), against the
/// cases every shell proves: `core/fixtures/attention.json`.
///
/// Each rule is its own test, named in `core/spec/platforms.json`, so a rule that
/// loses its proof here is named by the guard rather than hidden inside another.
/// The clearing cases go through `AttentionBridge` itself, with a stand-in for
/// Notification Center, so what is proven is what the app does with the page's
/// report and not only the rule it calls.
@MainActor
final class AttentionParityTests: XCTestCase {
    private struct Fixture: Decodable {
        let rules: [Rule]
        let presentation: [Presentation]
        let threads: [Threading]
        let replacing: [Replacing]
        let clearing: [Clearing]
    }

    private struct Rule: Decodable { let id: String; let rule: Int }

    private struct View: Decodable { let visible: Bool; let sessionKey: String?; let atLatest: Bool? }

    private struct Presentation: Decodable {
        let rule: Int
        let name: String
        let view: View?
        let about: String?
        let system: Bool
        let clears: Bool
    }

    private struct Notice: Decodable {
        let category: String
        let sessionKey: String?
        let thread: String?
        let interruption: String?
    }

    private struct Threading: Decodable {
        let name: String
        let notice: Notice
        let thread: String
        let timeSensitive: Bool
    }

    private struct Arrival: Decodable { let id: String; let thread: String }

    private struct Replacing: Decodable {
        let name: String
        let arrivals: [Arrival]
        let shown: [String]
    }

    private struct Clearing: Decodable {
        let rule: Int
        let name: String
        let delivered: [Arrival]
        let report: View
        let remaining: [String]
    }

    private func fixture() throws -> Fixture {
        try Fixtures.load("attention", as: Fixture.self)
    }

    /// Notification Center, recorded.
    private final class Center: AttentionCenter, @unchecked Sendable {
        private let lock = NSLock()
        private var shown: [Attention.Delivered]
        private(set) var removed: [String] = []

        init(_ shown: [Attention.Delivered]) { self.shown = shown }

        func delivered() async -> [Attention.Delivered] { lock.withLock { shown } }

        func remove(_ ids: [String]) {
            lock.withLock {
                removed += ids
                shown.removeAll { ids.contains($0.id) }
            }
        }

        var remaining: [String] { lock.withLock { shown.map(\.id) } }
    }

    /// The page's report, as the observer posts it, through the bridge.
    private func body(_ view: View?) -> [String: Any]? {
        guard let view else { return nil }
        return [
            "visible": view.visible,
            "sessionKey": view.sessionKey ?? NSNull(),
            "atLatest": view.atLatest ?? NSNull(),
        ]
    }

    private func presentation(rule: Int) throws {
        let cases = try fixture().presentation.filter { $0.rule == rule }
        XCTAssertFalse(cases.isEmpty, "rule \(rule) has cases")
        for c in cases {
            let inFront = c.view?.visible ?? false
            XCTAssertEqual(Attention.showsSystemNotification(appInFront: inFront), c.system, c.name)
            let thread = c.about ?? "human-mentioned"
            let cleared = Attention.cleared([.init(id: "n1", thread: thread)], by: Attention.Report(body(c.view)))
            XCTAssertEqual(!cleared.isEmpty, c.clears, c.name + ": the report clears the session exactly when it shows it in front")
        }
    }

    private func clearing(rule: Int) async throws {
        let cases = try fixture().clearing.filter { $0.rule == rule }
        XCTAssertFalse(cases.isEmpty, "rule \(rule) has clearing cases")
        for c in cases {
            let center = Center(c.delivered.map { .init(id: $0.id, thread: $0.thread) })
            let bridge = AttentionBridge()
            bridge.center = center
            bridge.clear(for: Attention.Report(body(c.report)))
            let expected = c.remaining
            for _ in 0..<50 where center.remaining != expected {
                try await Task.sleep(for: .milliseconds(20))
            }
            XCTAssertEqual(center.remaining, expected, c.name)
        }
    }

    func testRule1ViewingASessionAtItsLatestShowsNothingAndClearsIt() async throws {
        try presentation(rule: 1)
        try await clearing(rule: 1)
    }

    func testRule2ViewingASessionScrolledUpShowsNothingAndClearsIt() async throws {
        try presentation(rule: 2)
        try await clearing(rule: 2)
    }

    func testRule3AnotherSessionInFrontShowsNothingAndClearsOnlyItsOwn() async throws {
        try presentation(rule: 3)
        try await clearing(rule: 3)
    }

    func testRule4TheAppNotInFrontShowsTheNotificationAndClearsNothing() async throws {
        try presentation(rule: 4)
        try await clearing(rule: 4)
    }

    func testRule5OneThreadPerSessionReplacedAndBlockingAlertsTimeSensitive() throws {
        let fixture = try fixture()
        for c in fixture.threads {
            let json: [String: Any] = [
                "v": 1, "category": c.notice.category, "title": "t", "body": "b", "tag": "g", "path": "p",
                "sessionKey": c.notice.sessionKey ?? NSNull(),
                "thread": c.notice.thread ?? NSNull(),
                "interruption": c.notice.interruption ?? NSNull(),
            ]
            let notice = try JSONDecoder().decode(SealedNotice.self, from: JSONSerialization.data(withJSONObject: json))
            let content = UNMutableNotificationContent()
            notice.show(in: content)
            XCTAssertEqual(content.threadIdentifier, c.thread, c.name)
            XCTAssertEqual(content.interruptionLevel, c.timeSensitive ? .timeSensitive : .active, c.name)
        }
        for c in fixture.replacing {
            var shown: [Attention.Delivered] = []
            for a in c.arrivals {
                let replaced = Attention.replaced(shown, by: a.thread, except: a.id)
                shown.removeAll { replaced.contains($0.id) }
                shown.append(.init(id: a.id, thread: a.thread))
            }
            XCTAssertEqual(shown.map(\.id), c.shown, c.name)
        }
    }

    func testTheObserverIsTheSpecsAndNoClearIsAskedFor() throws {
        let url = try Fixtures.spec().appendingPathComponent("attention.json")
        let repo = try Data(contentsOf: url)
        let bundled = try XCTUnwrap(Bundle.main.url(forResource: "attention", withExtension: "json"), "the app did not bundle core/spec/attention.json")
        XCTAssertEqual(try Data(contentsOf: bundled), repo, "the bundled spec has diverged from the repo's")
        let spec = try XCTUnwrap(JSONSerialization.jsonObject(with: repo) as? [String: Any])
        XCTAssertEqual(AttentionBridge.script, spec["observerScript"] as? String)
        XCTAssertEqual(AttentionBridge.messageName, spec["messageName"] as? String)
        XCTAssertEqual(Attention.acceptsClear, spec["acceptsClear"] as? Bool, "the app's flag and the spec's disagree")
        XCTAssertEqual(Attention.timeSensitive, spec["timeSensitive"] as? String)
        XCTAssertEqual(Attention.blockingCategories, Set(spec["blockingCategories"] as? [String] ?? []))
        XCTAssertEqual(try fixture().rules.map(\.rule), [1, 2, 3, 4, 5])
    }
}
