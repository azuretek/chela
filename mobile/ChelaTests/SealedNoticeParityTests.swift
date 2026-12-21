import Foundation
import XCTest

@testable import Chela

/// The sealed attention notice, against the cases the JavaScript test opens too.
///
/// `core/fixtures/push-notice.json` holds notices sealed the way the gateway
/// seals them for the push relay, `core/test/push-notice.test.js` opens them with
/// Node's AES-GCM, and this opens them with the code the notification service
/// extension runs. A phone that read the format differently would show the relay's
/// placeholder for every alert, which reads as a broken relay rather than as a
/// wrong decoder.
final class SealedNoticeParityTests: XCTestCase {
    private struct Fixture: Decodable {
        let key: String
        let cases: [Case]
        let refused: [Refused]
    }

    private struct Case: Decodable {
        let name: String
        let sealed: String
        let notice: Notice
    }

    private struct Notice: Decodable {
        let v: Int
        let category: String
        let title: String
        let body: String
        let tag: String
        let path: String
        let sessionKey: String?
    }

    private struct Refused: Decodable {
        let name: String
        let sealed: String
        let key: String
    }

    func testEverySealedCaseOpensToItsNotice() throws {
        let fixture = try Fixtures.load("push-notice", as: Fixture.self)
        XCTAssertFalse(fixture.cases.isEmpty, "expected sealed cases")
        for testCase in fixture.cases {
            let opened = try XCTUnwrap(SealedNotice.open(testCase.sealed, key: fixture.key), testCase.name)
            XCTAssertEqual(opened.v, testCase.notice.v, testCase.name)
            XCTAssertEqual(opened.category, testCase.notice.category, testCase.name)
            XCTAssertEqual(opened.title, testCase.notice.title, testCase.name)
            XCTAssertEqual(opened.body, testCase.notice.body, testCase.name)
            XCTAssertEqual(opened.tag, testCase.notice.tag, testCase.name)
            XCTAssertEqual(opened.path, testCase.notice.path, testCase.name)
            XCTAssertEqual(opened.sessionKey, testCase.notice.sessionKey, testCase.name)
        }
    }

    func testANoticeThatDoesNotOpenIsRefused() throws {
        let fixture = try Fixtures.load("push-notice", as: Fixture.self)
        XCTAssertFalse(fixture.refused.isEmpty, "expected refused cases")
        for testCase in fixture.refused {
            XCTAssertNil(SealedNotice.open(testCase.sealed, key: testCase.key), testCase.name)
        }
    }

    func testTheBridgeAnswersOnlyItsTwoHooks() {
        XCTAssertTrue(PushBridge.script.contains("pushRegistration"))
        XCTAssertTrue(PushBridge.script.contains("takeAttentionPath"))
        XCTAssertTrue(PushBridge.script.contains("handlers.\(PushBridge.messageName)"))
    }

    @MainActor
    func testATappedPathIsTakenOnce() {
        AttentionPath.shared.open("approve/appr-1")
        XCTAssertEqual(AttentionPath.shared.take(), "approve/appr-1")
        XCTAssertNil(AttentionPath.shared.take())
        AttentionPath.shared.open("")
        XCTAssertNil(AttentionPath.shared.take())
    }
}
