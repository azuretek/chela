import Foundation
import UserNotifications
import XCTest

@testable import Nucleo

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
        let subtitle: String?
        let body: String
        let tag: String
        let path: String
        let sessionKey: String?
        let thread: String?
        let interruption: String?
        let at: Double?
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
            XCTAssertEqual(opened.subtitle, testCase.notice.subtitle, testCase.name)
            XCTAssertEqual(opened.body, testCase.notice.body, testCase.name)
            XCTAssertEqual(opened.tag, testCase.notice.tag, testCase.name)
            XCTAssertEqual(opened.path, testCase.notice.path, testCase.name)
            XCTAssertEqual(opened.sessionKey, testCase.notice.sessionKey, testCase.name)
            XCTAssertEqual(opened.thread, testCase.notice.thread, testCase.name)
            XCTAssertEqual(opened.interruption, testCase.notice.interruption, testCase.name)
            XCTAssertEqual(opened.at, testCase.notice.at, testCase.name)
        }
        XCTAssertTrue(fixture.cases.contains { $0.notice.at != nil }, "expected a case carrying the Gateway's time")
        XCTAssertTrue(fixture.cases.contains { $0.notice.thread != nil }, "expected a case naming its thread")
        XCTAssertTrue(fixture.cases.contains { $0.notice.thread == nil }, "expected an older gateway's case, which names none")
    }

    func testEachCaseIsShownWithASubtitleOnlyWhenItCarriesOne() throws {
        let fixture = try Fixtures.load("push-notice", as: Fixture.self)
        XCTAssertTrue(fixture.cases.contains { $0.notice.subtitle != nil }, "expected a case with a subtitle")
        XCTAssertTrue(fixture.cases.contains { $0.notice.subtitle == nil }, "expected a case without one")
        for testCase in fixture.cases {
            let opened = try XCTUnwrap(SealedNotice.open(testCase.sealed, key: fixture.key), testCase.name)
            let content = UNMutableNotificationContent()
            opened.show(in: content)
            XCTAssertEqual(content.title, testCase.notice.title, testCase.name)
            XCTAssertEqual(content.subtitle, testCase.notice.subtitle ?? "", testCase.name)
            XCTAssertEqual(content.body, testCase.notice.body, testCase.name)
            XCTAssertEqual(content.threadIdentifier, testCase.notice.thread ?? testCase.notice.sessionKey ?? testCase.notice.category, testCase.name)
            let blocking = testCase.notice.interruption.map { $0 == "time-sensitive" }
                ?? ["approval-requested", "agent-question"].contains(testCase.notice.category)
            XCTAssertEqual(content.interruptionLevel, blocking ? .timeSensitive : .active, testCase.name)
            XCTAssertEqual(content.userInfo["path"] as? String, testCase.notice.path, testCase.name)
            XCTAssertEqual(content.userInfo["tag"] as? String, testCase.notice.tag, testCase.name)
            // What a withdrawal is matched against (`Withdrawals.delivered`): the thread and the Gateway's time.
            XCTAssertEqual(content.userInfo["thread"] as? String, content.threadIdentifier, testCase.name)
            XCTAssertEqual(Withdrawals.time(content.userInfo["at"]), testCase.notice.at, testCase.name)
            let read = Withdrawals.delivered(id: "n", threadIdentifier: content.threadIdentifier, userInfo: content.userInfo)
            XCTAssertEqual(read, Withdrawals.Delivered(id: "n", thread: content.threadIdentifier, tag: testCase.notice.tag, at: testCase.notice.at), testCase.name)
        }
    }

    func testANoticeWithoutASubtitleLeavesThePlaceholdersAsItWas() {
        // An older gateway sends no subtitle, and an empty one is no subtitle, so
        // the alert keeps whatever subtitle the relay's placeholder had, as before.
        for subtitle in [nil, ""] as [String?] {
            let notice = SealedNotice(
                v: 1, category: "agent-finished", title: "Garden notes", subtitle: subtitle,
                body: "Reply ready", tag: "openclaw-agent-finished-run-1", path: "chat/ivy/garden", sessionKey: nil,
                thread: nil, interruption: nil
            )
            let content = UNMutableNotificationContent()
            content.subtitle = "from the relay"
            notice.show(in: content)
            XCTAssertEqual(content.subtitle, "from the relay", String(describing: subtitle))
            XCTAssertEqual(content.title, "Garden notes")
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
