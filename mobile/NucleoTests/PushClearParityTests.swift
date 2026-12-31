import Foundation
import XCTest

@testable import Nucleo

/// The sealed clear notice, against the cases the JavaScript test opens too:
/// `core/fixtures/push-clear.json` (issue 212).
///
/// Each case is opened with the code the app runs on a background push
/// (`SealedClear`) and applied through `ClearNotice` with a stand-in for
/// Notification Center, so what is proven is that the thread's notifications go and
/// every other one stays. An alert is never taken for a clear, and a clear that does
/// not open, is another version or names no thread is refused.
final class PushClearParityTests: XCTestCase {
    private struct Fixture: Decodable {
        let key: String
        let cases: [Case]
        let alert: Sealed
        let refused: [Sealed]
    }

    private struct Delivered: Decodable { let id: String; let thread: String }

    private struct Case: Decodable {
        let name: String
        let sealed: String
        let thread: String
        let delivered: [Delivered]
        let remaining: [String]
    }

    private struct Sealed: Decodable { let name: String; let sealed: String }

    private final class Center: AttentionCenter, @unchecked Sendable {
        private let lock = NSLock()
        private var shown: [Attention.Delivered]

        init(_ shown: [Attention.Delivered]) { self.shown = shown }

        func delivered() async -> [Attention.Delivered] { lock.withLock { shown } }

        func remove(_ ids: [String]) { lock.withLock { shown.removeAll { ids.contains($0.id) } } }

        var remaining: [String] { lock.withLock { shown.map(\.id) } }
    }

    func testEveryClearRemovesItsThreadAndNothingElse() async throws {
        let fixture = try Fixtures.load("push-clear", as: Fixture.self)
        XCTAssertFalse(fixture.cases.isEmpty, "expected clear cases")
        for c in fixture.cases {
            let thread = try XCTUnwrap(SealedClear.thread(c.sealed, key: fixture.key), c.name)
            XCTAssertEqual(thread, c.thread, c.name)
            let center = Center(c.delivered.map { .init(id: $0.id, thread: $0.thread) })
            _ = await ClearNotice.apply(thread, to: center)
            XCTAssertEqual(center.remaining, c.remaining, c.name)
        }
    }

    func testAnAlertIsNotAClearAndABadClearIsRefused() throws {
        let fixture = try Fixtures.load("push-clear", as: Fixture.self)
        XCTAssertNotNil(SealedNotice.open(fixture.alert.sealed, key: fixture.key), "the alert opens, as an alert")
        XCTAssertNil(SealedClear.thread(fixture.alert.sealed, key: fixture.key), fixture.alert.name)
        for r in fixture.refused {
            XCTAssertNil(SealedClear.thread(r.sealed, key: fixture.key), r.name)
            XCTAssertNil(SealedNotice.open(r.sealed, key: fixture.key), r.name + ": nor is it an alert")
        }
    }
}
