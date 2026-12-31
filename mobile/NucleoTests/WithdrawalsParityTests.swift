import Foundation
import XCTest

@testable import Nucleo

/// Catching up on withdrawn notifications on the iPhone, against the cases every
/// platform proves (`core/fixtures/withdrawals.json`) and the spec the app bundles
/// (`core/spec/attention.json`, withdrawals): which delivered notifications a page
/// removes (by Gateway time), what one answer does, a whole catch-up through `CatchUp`
/// step by step with a stand-in for Notification Center and a clock the steps move,
/// the cursor in the app group's defaults, and the statement the page is asked with.
/// `core/test/withdrawals.test.js` holds the script itself.
@MainActor
final class WithdrawalsParityTests: XCTestCase {
    private let origin = "https://gw.example"

    private func fixture() throws -> [String: Any] {
        let url = try Fixtures.fixtures().appendingPathComponent("withdrawals.json")
        return try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
    }

    private func spec() throws -> Withdrawals.Spec {
        let url = try Fixtures.spec().appendingPathComponent("attention.json")
        return try XCTUnwrap(Withdrawals.spec(from: Data(contentsOf: url)))
    }

    private func objects(_ value: Any?) -> [[String: Any]] { (value as? [[String: Any]]) ?? [] }

    private func strings(_ value: Any?) -> [String] { (value as? [String]) ?? [] }

    private func delivered(_ value: Any?) -> [Withdrawals.Delivered] {
        objects(value).map {
            Withdrawals.Delivered(id: $0["id"] as? String ?? "", thread: $0["thread"] as? String, tag: $0["tag"] as? String, at: Withdrawals.time($0["at"]))
        }
    }

    private func withdrawals(_ value: Any?) -> [Withdrawals.Withdrawal] {
        objects(value).map { Withdrawals.Withdrawal(thread: $0["thread"] as? String ?? "", tags: strings($0["tags"]), at: Withdrawals.time($0["at"])) }
    }

    private func mark(_ value: Any?) -> Withdrawals.Mark? {
        guard let json = value as? [String: Any], let cursor = json["cursor"] as? String else { return nil }
        return Withdrawals.Mark(cursor: cursor, who: json["who"] as? String ?? "")
    }

    /// The cursors a catch-up asked the page with, and who for, in order.
    @MainActor
    private final class Asks {
        var list: [Withdrawals.Mark] = []
    }

    /// The clock a call's time in flight is measured on.
    @MainActor
    private final class Clock {
        var now = Date(timeIntervalSince1970: 1_767_000_000)
    }

    private final class Store: CursorStore {
        var marks: [String: Withdrawals.Mark] = [:]
        func mark(for origin: String) -> Withdrawals.Mark? { marks[origin] }
        func store(_ mark: Withdrawals.Mark, for origin: String) { marks[origin] = mark }
        func clear(for origin: String) { marks[origin] = nil }
    }

    private final class Center: WithdrawalsCenter, @unchecked Sendable {
        private let lock = NSLock()
        private var shown: [Withdrawals.Delivered]

        init(_ shown: [Withdrawals.Delivered]) { self.shown = shown }

        func withdrawable() async -> [Withdrawals.Delivered] { lock.withLock { shown } }

        func remove(_ ids: [String]) { lock.withLock { shown.removeAll { ids.contains($0.id) } } }

        var remaining: [String] { lock.withLock { shown.map(\.id) } }
    }

    func testTheSpecWasBundledAndPinsTheContract() throws {
        let spec = try spec()
        XCTAssertEqual(Withdrawals.bundled, spec, "the bundled spec is the repository's")
        XCTAssertEqual(spec.method, "attention.withdrawals.since")
        XCTAssertEqual(spec.maxRounds, try fixture()["maxRounds"] as? Int)
        XCTAssertEqual(spec.flightMs, try fixture()["flightMs"] as? Int)
        XCTAssertEqual(Set(spec.retryCodes), ["UNAVAILABLE", "TIMEOUT"])
        XCTAssertEqual(WithdrawalsBridge.script, spec.script)
        XCTAssertTrue(spec.script.contains("handlers." + spec.messageName))
    }

    func testANotificationGoesWhenItsThreadOrItsTagWasWithdrawnNoEarlierThanItWasSent() throws {
        let cases = objects(try fixture()["matching"])
        XCTAssertGreaterThanOrEqual(cases.count, 11)
        for c in cases {
            let name = c["name"] as? String ?? ""
            let shown = delivered(c["delivered"])
            let gone = Withdrawals.withdrawn(shown, withdrawals(c["withdrawals"]))
            XCTAssertEqual(shown.map(\.id).filter { !gone.contains($0) }, strings(c["remaining"]), name)
        }
    }

    func testEveryAnswerStoresAsksAndStopsAsItsCaseSays() throws {
        let spec = try spec()
        let fixture = try fixture()
        for c in objects(fixture["replies"]) {
            let name = c["name"] as? String ?? ""
            let reply = Withdrawals.read(c["reply"], retryCodes: Set(spec.retryCodes))
            let kind: String?
            var read: [Withdrawals.Withdrawal] = []
            var who: String?
            switch reply {
            case .page(_, let answered, let w, _, _): kind = "page"; read = w; who = answered
            case .error(_, let answered, _, _): kind = "error"; who = answered
            case .trigger: kind = "trigger"
            case .none: kind = nil
            }
            XCTAssertEqual(kind, c["kind"] as? String, name)
            XCTAssertEqual(read, withdrawals(c["withdrawals"]), name)
            XCTAssertEqual(who, c["who"] as? String, name + ": who")
            let step = Withdrawals.step(reply, round: c["round"] as? Int ?? -1, maxRounds: fixture["maxRounds"] as? Int ?? 0)
            XCTAssertEqual(step, Withdrawals.Step(store: c["store"] as? String, again: c["again"] as? String, stop: c["stop"] as? Bool ?? false), name)
        }
    }

    func testEveryCatchUpPagesThroughKeepsOneCallInFlightAndFollowsTheSignedInProfile() async throws {
        let spec = try spec()
        let sessions = objects(try fixture()["sessions"])
        XCTAssertGreaterThanOrEqual(sessions.count, 12)
        for c in sessions {
            let name = c["name"] as? String ?? ""
            let store = Store()
            if let stored = mark(c["stored"]) { store.marks[origin] = stored }
            let center = Center(delivered(c["delivered"]))
            let asks = Asks()
            let clock = Clock()
            let catchUp = CatchUp(
                spec: spec, store: store, center: center, stopped: StoppedOrigins(),
                now: { clock.now },
                ask: { [origin] at, cursor, who in
                    XCTAssertEqual(at, origin)
                    asks.list.append(Withdrawals.Mark(cursor: cursor, who: who))
                }
            )
            for s in objects(c["steps"]) {
                if s["begin"] as? Bool == true {
                    catchUp.begin(origin)
                } else if let message = s["message"] {
                    await catchUp.receive(origin, Withdrawals.read(message, retryCodes: Set(spec.retryCodes)))
                } else if let ms = s["advance"] as? Double {
                    clock.now = clock.now.addingTimeInterval(ms / 1000)
                }
            }
            XCTAssertEqual(asks.list, objects(c["asks"]).compactMap(mark), name + ": asks")
            XCTAssertEqual(store.marks[origin], mark(c["storedAfter"]), name + ": stored")
            XCTAssertEqual(center.remaining, strings(c["remaining"]), name + ": remaining")
            XCTAssertEqual(catchUp.inFlight(origin), c["inFlight"] as? Bool, name + ": in flight")
        }
    }

    func testTheCursorIsStoredOnlyOnceItsPageWasApplied() async throws {
        let spec = try spec()
        final class Watched: CursorStore {
            let center: Center
            var removedWhenStored: [String]?
            init(_ center: Center) { self.center = center }
            func mark(for origin: String) -> Withdrawals.Mark? { nil }
            func store(_ mark: Withdrawals.Mark, for origin: String) { removedWhenStored = center.remaining }
            func clear(for origin: String) {}
        }
        let center = Center([Withdrawals.Delivered(id: "n1", thread: "t-a", tag: nil, at: 1)])
        let store = Watched(center)
        let catchUp = CatchUp(spec: spec, store: store, center: center, stopped: StoppedOrigins()) { _, _, _ in }
        catchUp.begin(origin)
        await catchUp.receive(origin, .page(asked: "", who: "", withdrawals: [Withdrawals.Withdrawal(thread: "t-a", tags: [], at: 2)], cursor: "c1", complete: true))
        XCTAssertEqual(store.removedWhenStored, [], "the notification was gone before the cursor moved")
    }

    func testACatchUpStopsAtMaxRoundsWhenTheGatewayNeverSaysComplete() async throws {
        let spec = try spec()
        let asks = Asks()
        let catchUp = CatchUp(spec: spec, store: Store(), center: Center([]), stopped: StoppedOrigins()) { _, cursor, who in
            asks.list.append(Withdrawals.Mark(cursor: cursor, who: who))
        }
        catchUp.begin(origin)
        var n = 0
        while asks.list.count > n && n < 100 {
            let asked = asks.list[n].cursor
            n += 1
            await catchUp.receive(origin, .page(asked: asked, who: "", withdrawals: [], cursor: "c\(n)", complete: false))
        }
        XCTAssertEqual(asks.list.count, spec.maxRounds)
    }

    func testTheCursorIsKeptPerOriginInTheGroupDefaultsAndAnEarlierBuildsIsMovedThere() throws {
        let suite = "chela.tests.withdrawals.\(UUID().uuidString)"
        let group = try XCTUnwrap(UserDefaults(suiteName: suite + ".group"))
        let legacy = try XCTUnwrap(UserDefaults(suiteName: suite + ".app"))
        defer {
            group.removePersistentDomain(forName: suite + ".group")
            legacy.removePersistentDomain(forName: suite + ".app")
        }
        legacy.set([origin: "c3"], forKey: DefaultsCursorStore.key)
        let store = DefaultsCursorStore(defaults: group, legacy: legacy)
        XCTAssertEqual(store.mark(for: origin), Withdrawals.Mark(cursor: "c3", who: ""), "an earlier build's bare cursor, as issued to no one")
        XCTAssertNil(legacy.dictionary(forKey: DefaultsCursorStore.key), "moved, not copied")
        store.store(Withdrawals.Mark(cursor: "c7", who: "scope-ana"), for: origin)
        store.store(Withdrawals.Mark(cursor: "x1", who: ""), for: "https://other.example")
        let again = DefaultsCursorStore(defaults: group)
        XCTAssertEqual(again.mark(for: origin), Withdrawals.Mark(cursor: "c7", who: "scope-ana"))
        again.clear(for: origin)
        XCTAssertNil(DefaultsCursorStore(defaults: group).mark(for: origin))
        XCTAssertEqual(DefaultsCursorStore(defaults: group).mark(for: "https://other.example"), Withdrawals.Mark(cursor: "x1", who: ""), "only that origin")
    }

    func testTheAppNamesItsAppGroup() {
        XCTAssertEqual(Bundle.main.object(forInfoDictionaryKey: "NucleoAppGroup") as? String, "group." + (Bundle.main.bundleIdentifier ?? "?"))
    }

    func testTheStatementIsTheGlobalCalledWithTheQuotedCursorAndWho() throws {
        let spec = try spec()
        for c in objects(try fixture()["statements"]) {
            XCTAssertEqual(spec.statement(c["cursor"] as? String ?? "?", who: c["who"] as? String ?? "?"), c["statement"] as? String)
        }
    }
}
