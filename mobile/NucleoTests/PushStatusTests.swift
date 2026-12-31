import Foundation
import JavaScriptCore
import XCTest

@testable import Nucleo

/// Settings, Notifications: the row's state for every combination of push facts,
/// the gateway's refusals in plain words, and the observer that carries the
/// gateway's answer out of the page.
///
/// The refusal sentences are the ones `push.native.register` answers with on the
/// gateway, quoted as it sends them, so a reworded refusal there fails a case here
/// instead of falling silently through to the quoted fallback.
@MainActor
final class PushStatusTests: XCTestCase {
    private let at = Date(timeIntervalSince1970: 1_800_000_000)
    private func when(_ date: Date) -> String { "at the test time" }

    private func facts(
        configured: Bool = true,
        authorization: PushStatus.Authorization = .allowed,
        hasToken: Bool = true,
        handedOver: Bool = false,
        outcome: PushStatus.Outcome? = nil,
        keyUnavailable: Bool = false,
        gatewayName: String? = "Studio"
    ) -> PushStatus.Facts {
        PushStatus.Facts(
            configured: configured,
            authorization: authorization,
            hasToken: hasToken,
            handedOver: handedOver,
            outcome: outcome,
            keyUnavailable: keyUnavailable,
            gatewayName: gatewayName
        )
    }

    private func refused(_ code: String, _ message: String, reason: String? = nil) -> PushStatus.Outcome {
        PushStatus.Outcome(ok: false, code: code, message: message, relayReason: reason, at: at)
    }

    private func derive(_ facts: PushStatus.Facts) -> PushStatus {
        PushStatus.derive(facts, when: when)
    }

    // MARK: The states

    func testABuildWithoutTheFirebaseConfigSaysPushIsNotInIt() {
        let status = derive(facts(configured: false, outcome: PushStatus.Outcome(ok: true, at: at)))
        XCTAssertEqual(status.kind, .notBuilt)
        XCTAssertNil(status.action)
        XCTAssertTrue(status.detail.contains("Firebase config"))
    }

    func testRefusedNotificationsOfferTheWayToIOSSettingsEvenWhenRegistered() {
        // A registered device whose notifications were switched off afterwards still
        // shows nothing, so the refusal wins over the gateway's success.
        let status = derive(facts(authorization: .denied, outcome: PushStatus.Outcome(ok: true, at: at)))
        XCTAssertEqual(status.kind, .notAllowed)
        XCTAssertEqual(status.action, PushStatus.openNotificationSettings)
        XCTAssertEqual(status.tone, "warn")
    }

    func testNoTokenYetIsWaitingForOne() {
        let allowed = derive(facts(hasToken: false))
        XCTAssertEqual(allowed.kind, .waitingForToken)
        XCTAssertTrue(allowed.detail.contains("Notifications are allowed"))

        let notAsked = derive(facts(authorization: .notAsked, hasToken: false))
        XCTAssertEqual(notAsked.kind, .waitingForToken)
        XCTAssertTrue(notAsked.detail.contains("asks to send notifications"))
        XCTAssertNil(notAsked.action, "there is nothing in iOS Settings to change before iOS has asked")
    }

    func testAHandedOverRegistrationIsRegisteringWithTheNamedGateway() {
        let status = derive(facts(handedOver: true))
        XCTAssertEqual(status.kind, .registering)
        XCTAssertTrue(status.detail.contains("Studio"))
    }

    func testATokenTheGatewayHasNotAskedForIsSaidPlainly() {
        let status = derive(facts(hasToken: true, handedOver: false, gatewayName: nil))
        XCTAssertEqual(status.kind, .registering)
        XCTAssertTrue(status.detail.contains("has not asked for it yet"))
        XCTAssertTrue(status.detail.contains("this gateway"))
    }

    func testRegisteredSaysWithWhichGatewayAndWhen() {
        let status = derive(facts(outcome: PushStatus.Outcome(ok: true, at: at)))
        XCTAssertEqual(status.kind, .registered)
        XCTAssertEqual(status.tone, "ok")
        XCTAssertTrue(status.detail.hasPrefix("Registered with Studio at the test time."), status.detail)
    }

    func testSwitchedOffOnTheGatewayIsNotAFailure() {
        let status = derive(facts(outcome: refused("UNAVAILABLE", "native push is switched off on this Gateway")))
        XCTAssertEqual(status.kind, .switchedOff)
        XCTAssertEqual(status.detail, "Studio has native push switched off, so it sends no notifications to phones.")
        let unnamed = derive(facts(outcome: refused("UNAVAILABLE", "native push is switched off on this Gateway"), gatewayName: ""))
        XCTAssertTrue(unnamed.detail.hasPrefix("This gateway has"), unnamed.detail)
    }

    func testARelayFailureIsAFailureThoughItSharesTheCode() {
        let status = derive(facts(outcome: refused(
            "UNAVAILABLE", "the push relay did not register this device", reason: "relay-unreachable"
        )))
        XCTAssertEqual(status.kind, .failed)
        XCTAssertEqual(status.tone, "err")
        XCTAssertEqual(status.detail, "The gateway could not reach the push relay. It tries again the next time Núcleo connects.")
    }

    func testAKeyTheKeychainWouldNotKeepIsAFailure() {
        let status = derive(facts(keyUnavailable: true))
        XCTAssertEqual(status.kind, .failed)
        XCTAssertTrue(status.detail.contains("Keychain"))
    }

    func testEveryKindIsReachable() {
        let reached: Set<PushStatus.Kind> = [
            derive(facts(configured: false)).kind,
            derive(facts(authorization: .denied)).kind,
            derive(facts(hasToken: false)).kind,
            derive(facts(handedOver: true)).kind,
            derive(facts(outcome: PushStatus.Outcome(ok: true, at: at))).kind,
            derive(facts(outcome: refused("INVALID_REQUEST", "invalid native push registration"))).kind,
            derive(facts(outcome: refused("UNAVAILABLE", "native push is switched off on this Gateway"))).kind,
        ]
        XCTAssertEqual(reached, Set(PushStatus.Kind.allCases))
    }

    // MARK: The gateway's refusals

    func testEachRefusalTheGatewayMakesReadsInPlainWords() {
        let cases: [(code: String, message: String, reason: String?, expected: String)] = [
            ("INVALID_REQUEST", "the push relay reports this token reaches no device", nil,
             "The push relay says this iPhone's push token reaches no device. Reopening Núcleo gets a fresh token."),
            ("UNAVAILABLE", "the push relay did not register this device", "relay-refused",
             "The push relay refused to register this iPhone. It tries again the next time Núcleo connects."),
            ("UNAVAILABLE", "the push relay did not register this device", nil,
             "The push relay did not register this iPhone. It tries again the next time Núcleo connects."),
            ("INVALID_REQUEST", "native push requires a paired device", nil,
             "This connection is not a paired device, so the gateway has nowhere to keep the registration. Pair this iPhone with the gateway."),
            ("INVALID_REQUEST", "native push requires an authenticated user profile when Gateway roles are enabled", nil,
             "The gateway has roles switched on and this connection is not signed in to a user profile."),
            ("INVALID_REQUEST", "invalid native push registration", nil,
             "The gateway refused the token or key this iPhone sent as malformed."),
            ("INVALID_REQUEST", "unknown method: push.native.register", nil,
             "This gateway does not offer native push. It needs a version with push.native.register."),
            ("INVALID_REQUEST", "missing scope: operator.write", nil,
             "This connection is not allowed to register for push. It needs write access to the gateway."),
            ("UNAVAILABLE", "disk full", nil, "The gateway said: disk full"),
        ]
        for item in cases {
            XCTAssertEqual(
                PushStatus.failureReason(code: item.code, message: item.message, relayReason: item.reason),
                item.expected,
                item.message
            )
        }
        XCTAssertEqual(PushStatus.failureReason(code: "UNAVAILABLE", message: nil, relayReason: nil),
                       "The gateway refused the registration (UNAVAILABLE).")
        XCTAssertEqual(PushStatus.failureReason(code: nil, message: "  ", relayReason: nil),
                       "The gateway refused the registration without a reason.")
    }

    func testOnlyTheSwitchedOffSentenceUnderUnavailableIsSwitchedOff() {
        XCTAssertTrue(PushStatus.isSwitchedOff(code: "UNAVAILABLE", message: "native push is switched off on this Gateway"))
        XCTAssertFalse(PushStatus.isSwitchedOff(code: "UNAVAILABLE", message: "the push relay did not register this device"))
        XCTAssertFalse(PushStatus.isSwitchedOff(code: "INVALID_REQUEST", message: "native push is switched off on this Gateway"))
    }

    // MARK: Reading what the page posts

    func testTheOutcomePayloadIsReadDefensively() {
        let read = PushStatus.outcome(from: ["ok": true, "code": NSNull(), "message": 4, "reason": ""], at: at)
        XCTAssertEqual(read, PushStatus.Outcome(ok: true, code: nil, message: nil, relayReason: nil, at: at))
        let missing = PushStatus.outcome(from: [:], at: at)
        XCTAssertFalse(missing.ok, "a payload without ok is not a success")
    }

    func testAPageAndAGatewayAddressNameOneOrigin() throws {
        XCTAssertEqual(PushStatus.origin(scheme: "https", host: "Gateway.Example", port: 0), "https://gateway.example")
        XCTAssertEqual(PushStatus.origin(scheme: "https", host: "gateway.example", port: 443), "https://gateway.example")
        XCTAssertEqual(PushStatus.origin(scheme: "http", host: "gateway.example", port: 18789), "http://gateway.example:18789")
        let url = try XCTUnwrap(URL(string: "https://gateway.example:443/chat?x=1"))
        XCTAssertEqual(PushStatus.origin(of: url), "https://gateway.example")
        XCTAssertNil(PushStatus.origin(scheme: "https", host: "", port: nil))
    }

    // MARK: The observer in the page

    /// The bridge's document-start script, run against a stand-in socket and
    /// message handler, so what reaches `outcome(from:)` is what the script posts.
    private func page() throws -> JSContext {
        let context = try XCTUnwrap(JSContext())
        context.exceptionHandler = { _, exception in
            XCTFail("the page threw: \(exception?.toString() ?? "?")")
        }
        context.evaluateScript("""
        var window = globalThis;
        var posted = [];
        window.webkit = { messageHandlers: { \(PushBridge.messageName): {
          postMessage: function (m) { posted.push(m); return { catch: function () {} }; }
        } } };
        function WebSocket() { this.listeners = []; this.sent = []; }
        WebSocket.prototype.send = function (data) { this.sent.push(data); };
        WebSocket.prototype.addEventListener = function (type, fn) { if (type === "message") { this.listeners.push(fn); } };
        WebSocket.prototype.removeEventListener = function (type, fn) {
          this.listeners = this.listeners.filter(function (g) { return g !== fn; });
        };
        WebSocket.prototype.deliver = function (frame) {
          var list = this.listeners.slice();
          for (var i = 0; i < list.length; i += 1) { list[i]({ data: JSON.stringify(frame) }); }
        };
        """)
        context.evaluateScript(PushBridge.script)
        return context
    }

    private func posted(_ context: JSContext) throws -> [[String: Any]] {
        let text = try XCTUnwrap(context.evaluateScript("JSON.stringify(posted)")?.toString())
        return try XCTUnwrap(JSONSerialization.jsonObject(with: Data(text.utf8)) as? [[String: Any]])
    }

    func testTheGatewaysAnswerToTheRegistrationIsPostedOnce() throws {
        let context = try page()
        context.evaluateScript("""
        var ws = new WebSocket();
        var frame = JSON.stringify({ type: "req", id: "7", method: "\(PushBridge.registerMethod)", params: {} });
        ws.send(frame);
        ws.deliver({ type: "res", id: "6", ok: false });
        ws.deliver({ type: "event", event: "tick" });
        ws.deliver({ type: "res", id: "7", ok: true, payload: { registered: true, platform: "ios" } });
        ws.deliver({ type: "res", id: "7", ok: false });
        """)
        let reports = try posted(context)
        XCTAssertEqual(reports.count, 1, "the answer is reported once, and only the answer to the registration")
        XCTAssertEqual(reports.first?["type"] as? String, "outcome")
        XCTAssertEqual(PushStatus.outcome(from: try XCTUnwrap(reports.first), at: at).ok, true)
        XCTAssertEqual(context.evaluateScript("ws.sent.length === 1 && ws.sent[0] === frame")?.toBool(), true,
                       "the page's frame went out as the same bytes")
        XCTAssertEqual(context.evaluateScript("ws.listeners.length")?.toInt32(), 0, "the watch is removed once answered")
    }

    func testARefusalCarriesTheGatewaysCodeMessageAndRelayReasonToTheRow() throws {
        let context = try page()
        context.evaluateScript("""
        var ws = new WebSocket();
        ws.send(JSON.stringify({ type: "req", id: "r1", method: "\(PushBridge.registerMethod)", params: {} }));
        ws.deliver({ type: "res", id: "r1", ok: false, error: {
          code: "UNAVAILABLE", message: "the push relay did not register this device", details: { reason: "relay-refused" }
        } });
        """)
        let report = try XCTUnwrap(try posted(context).first)
        let status = derive(facts(outcome: PushStatus.outcome(from: report, at: at)))
        XCTAssertEqual(status.kind, .failed)
        XCTAssertEqual(status.detail, "The push relay refused to register this iPhone. It tries again the next time Núcleo connects.")
    }

    func testOtherFramesAreNeitherWatchedNorChangedAndASecondInstallDoesNotStack() throws {
        let context = try page()
        context.evaluateScript(PushBridge.script)
        context.evaluateScript("""
        var ws = new WebSocket();
        ws.send(JSON.stringify({ type: "req", id: "c1", method: "chat.send", params: { text: "hi" } }));
        ws.send("not json");
        var afterOthers = ws.listeners.length;
        ws.send(JSON.stringify({ type: "req", id: "r2", method: "\(PushBridge.registerMethod)", params: {} }));
        var afterRegister = ws.listeners.length;
        """)
        XCTAssertEqual(context.evaluateScript("afterOthers")?.toInt32(), 0)
        XCTAssertEqual(context.evaluateScript("afterRegister")?.toInt32(), 1, "a second install would watch twice")
        XCTAssertEqual(context.evaluateScript("ws.sent.length")?.toInt32(), 3)
        XCTAssertEqual(context.evaluateScript("typeof window.openclawShell.pushRegistration")?.toString(), "function")
    }
}
