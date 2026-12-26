import Foundation
import XCTest

@testable import Chela

/// Catching up on withdrawn notifications on the iPhone, against the cases every
/// platform proves (`core/fixtures/withdrawals.json`) and the spec the app bundles
/// (`core/spec/attention.json`, withdrawals): which delivered notifications a page
/// removes, what one answer does, a whole catch-up through `CatchUp` with a stand-in
/// for Notification Center, and the statement the page is asked with.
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
        objects(value).map { Withdrawals.Delivered(id: $0["id"] as? String ?? "", thread: $0["thread"] as? String, tag: $0["tag"] as? String) }
    }

    private func withdrawals(_ value: Any?) -> [Withdrawals.Withdrawal] {
        objects(value).map { Withdrawals.Withdrawal(thread: $0["thread"] as? String ?? "", tags: strings($0["tags"])) }
    }

    /// The cursors a catch-up asked the page with, in order.
    @MainActor
    private final class Asks {
        var list: [String] = []
    }

    private final class Store: CursorStore {
        var cursors: [String: String] = [:]
        func cursor(for origin: String) -> String? { cursors[origin] }
        func store(_ cursor: String, for origin: String) { cursors[origin] = cursor }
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
        XCTAssertEqual(Set(spec.retryCodes), ["UNAVAILABLE", "TIMEOUT"])
        XCTAssertEqual(WithdrawalsBridge.script, spec.script)
        XCTAssertTrue(spec.script.contains("handlers." + spec.messageName))
    }

    func testANotificationGoesWhenItsThreadOrItsTagWasWithdrawn() throws {
        let cases = objects(try fixture()["matching"])
        XCTAssertGreaterThanOrEqual(cases.count, 5)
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
            switch reply {
            case .page(_, let w, _, _): kind = "page"; read = w
            case .error: kind = "error"
            case .none: kind = nil
            }
            XCTAssertEqual(kind, c["kind"] as? String, name)
            XCTAssertEqual(read, withdrawals(c["withdrawals"]), name)
            let step = Withdrawals.step(reply, round: c["round"] as? Int ?? -1, maxRounds: fixture["maxRounds"] as? Int ?? 0)
            XCTAssertEqual(step, Withdrawals.Step(store: c["store"] as? String, again: c["again"] as? String, stop: c["stop"] as? Bool ?? false), name)
        }
    }

    func testEveryCatchUpPagesThroughAndAnOriginThatRefusedIsAskedNoMore() async throws {
        let spec = try spec()
        let sessions = objects(try fixture()["sessions"])
        XCTAssertFalse(sessions.isEmpty)
        for c in sessions {
            let name = c["name"] as? String ?? ""
            let store = Store()
            if let stored = c["stored"] as? String { store.cursors[origin] = stored }
            let center = Center(delivered(c["delivered"]))
            let asks = Asks()
            let catchUp = CatchUp(spec: spec, store: store, center: center, stopped: StoppedOrigins()) { [origin] at, cursor in
                XCTAssertEqual(at, origin)
                asks.list.append(cursor)
            }
            catchUp.begin(origin)
            for r in objects(c["replies"]) {
                await catchUp.receive(origin, Withdrawals.read(r, retryCodes: Set(spec.retryCodes)))
            }
            XCTAssertEqual(asks.list, strings(c["asks"]), name + ": asks")
            XCTAssertEqual(store.cursors[origin], c["storedAfter"] as? String, name + ": stored")
            XCTAssertEqual(center.remaining, strings(c["remaining"]), name + ": remaining")
            asks.list.removeAll()
            catchUp.begin(origin)
            XCTAssertEqual(asks.list, strings(c["next"]), name + ": next foreground")
        }
    }

    func testACatchUpStopsAtMaxRoundsWhenTheGatewayNeverSaysComplete() async throws {
        let spec = try spec()
        let asks = Asks()
        let catchUp = CatchUp(spec: spec, store: Store(), center: Center([]), stopped: StoppedOrigins()) { _, cursor in asks.list.append(cursor) }
        catchUp.begin(origin)
        var n = 0
        while asks.list.count > n && n < 100 {
            let asked = asks.list[n]
            n += 1
            await catchUp.receive(origin, .page(asked: asked, withdrawals: [], cursor: "c\(n)", complete: false))
        }
        XCTAssertEqual(asks.list.count, spec.maxRounds)
    }

    func testTheStatementIsTheGlobalCalledWithTheQuotedCursor() throws {
        let spec = try spec()
        for c in objects(try fixture()["statements"]) {
            XCTAssertEqual(spec.statement(c["cursor"] as? String ?? "?"), c["statement"] as? String)
        }
    }
}
