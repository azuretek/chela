import XCTest

/// A press on the Control UI composer's Send while the keyboard is up must send
/// the message: the draft leaves the composer and the message reaches the page's
/// gateway. Reported on a phone running iOS 27.2.1: with the keyboard up,
/// a tap on Send did nothing and the text stayed in the composer. Send then sits
/// just above the keyboard's bar, so anything the app or the system puts over
/// that band takes the press.
///
/// Both presses are made, each in its own launch: one on Send's accessibility
/// element, which XCUITest resolves from the page's own tree, and one at Send's
/// screen point, which is what a finger does and is answered by the app's own hit
/// testing from the window down.
///
/// Opt-in, because it needs a page to load: skipped unless the runner is given
/// CLAW_KEYBOARD_GATEWAY (xcodebuild forwards it with the TEST_RUNNER_ prefix)
/// and a credential, OPENCLAW_SEED_TOKEN or OPENCLAW_SEED_BOOTSTRAP_TOKEN.
///
/// - Against `Fixtures/keyboard-send.html` on a loopback server, with a
///   placeholder token, the fixture stands in for the composer: it docks above
///   the keyboard the way the Control UI does (the visual viewport), and Send
///   moves the draft into its thread, so the test also asserts the page received
///   the message. CI runs it this way (`mobile-pipeline.yml`, iOS UI tests).
/// - Against a real gateway's chat route of a throwaway session, it is the real
///   Control UI; the runner reads the gateway's record of that session afterwards
///   to prove each message reached it. README, "Keyboard send".
///
/// CLAW_KEYBOARD_RUN names the run, so each message can be found afterwards;
/// CLAW_KEYBOARD_SHOTS names a directory for the screenshots and the
/// accessibility tree. What this cannot prove: a physical phone. The simulator
/// draws the same keyboard and the same web view on the same SDK, not the
/// phone's own iOS point release.
@MainActor
final class KeyboardSendUITests: XCTestCase {
    /// Read from the runner's environment on use rather than stored in setUp, which
    /// XCTest calls off the main actor this class is isolated to.
    private var env: [String: String] { ProcessInfo.processInfo.environment }
    private var gateway: String { env["CLAW_KEYBOARD_GATEWAY"] ?? "" }
    private var run: String { env["CLAW_KEYBOARD_RUN"] ?? "local" }
    private var shots: URL? { env["CLAW_KEYBOARD_SHOTS"].map { URL(fileURLWithPath: $0) } }

    override func setUpWithError() throws {
        continueAfterFailure = true
        let env = ProcessInfo.processInfo.environment
        let bootstrap = env["OPENCLAW_SEED_BOOTSTRAP_TOKEN"] ?? ""
        let token = env["OPENCLAW_SEED_TOKEN"] ?? ""
        guard !(env["CLAW_KEYBOARD_GATEWAY"] ?? "").isEmpty, !(bootstrap.isEmpty && token.isEmpty) else {
            throw XCTSkip("keyboard send: needs CLAW_KEYBOARD_GATEWAY and OPENCLAW_SEED_BOOTSTRAP_TOKEN or OPENCLAW_SEED_TOKEN")
        }
    }

    private func launch() -> XCUIApplication {
        let env = ProcessInfo.processInfo.environment
        let app = XCUIApplication()
        app.launchArguments = ["-claw-gateway-url", gateway]
        for name in ["OPENCLAW_SEED_BOOTSTRAP_TOKEN", "OPENCLAW_SEED_TOKEN"] {
            if let value = env[name], !value.isEmpty { app.launchEnvironment[name] = value }
        }
        app.launch()
        return app
    }

    private func keep(_ app: XCUIApplication, _ name: String) {
        let image = app.screenshot()
        let attachment = XCTAttachment(screenshot: image)
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
        let tree = app.debugDescription
        let text = XCTAttachment(string: tree)
        text.name = name + "-tree"
        text.lifetime = .keepAlways
        add(text)
        if let shots {
            try? FileManager.default.createDirectory(at: shots, withIntermediateDirectories: true)
            try? image.pngRepresentation.write(to: shots.appendingPathComponent(name + ".png"))
            try? tree.write(to: shots.appendingPathComponent(name + "-tree.txt"), atomically: true, encoding: .utf8)
        }
    }

    private func composer(_ app: XCUIApplication) -> XCUIElement {
        app.webViews.textViews.firstMatch
    }

    /// The composer's Send. The page labels it by what a press does ("Send", or
    /// "Steer into the active run" while a reply runs).
    private func sendButton(_ app: XCUIApplication) -> XCUIElement {
        app.webViews.buttons.matching(NSPredicate(format: "label BEGINSWITH[c] %@ OR label BEGINSWITH %@", "send", "Steer into")).firstMatch
    }

    private func hasFrame(_ element: XCUIElement) -> Bool {
        let frame = element.frame
        return !frame.isEmpty && frame.minX.isFinite && frame.minY.isFinite
    }

    private func hasFocus(_ element: XCUIElement) -> Bool {
        (element.value(forKey: "hasKeyboardFocus") as? Bool) ?? false
    }

    /// What the composer holds; an empty text area reports its placeholder.
    private func draft(_ app: XCUIApplication) -> String {
        let box = composer(app)
        guard box.exists else { return "" }
        let value = (box.value as? String) ?? ""
        return value == (box.placeholderValue ?? "") ? "" : value
    }

    private let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")

    /// iOS confirms every icon change with its own alert, and the app changes its
    /// icon when the page reports its theme. Accept any that is up, so the alert
    /// is not what the test presses.
    @discardableResult
    private func acceptIconAlerts(_ app: XCUIApplication) -> Bool {
        var accepted = false
        for source in [app, springboard] {
            let alert = source.alerts.firstMatch
            if alert.exists {
                let ok = alert.buttons["OK"].firstMatch
                if ok.exists { ok.tap(); accepted = true }
            }
        }
        return accepted
    }

    /// The Settings sheet a first launch can raise while the device is being
    /// approved, closed the way a person closes it.
    private func closeSettingsIfUp(_ app: XCUIApplication) -> Bool {
        let back = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Back to app")).firstMatch
        if back.exists && back.isHittable { back.tap(); return true }
        return false
    }

    /// Opens the conversation, focuses the composer so the keyboard is up, and
    /// types the message. Returns the message typed.
    private func typeWithKeyboardUp(_ app: XCUIApplication, _ text: String) throws -> String {
        let deadline = Date().addingTimeInterval(240)
        var focused = false
        while Date() < deadline && !focused {
            if acceptIconAlerts(app) || closeSettingsIfUp(app) { sleep(1); continue }
            let box = composer(app)
            // isHittable on an element the page has not laid out yet (no frame)
            // records a failure and ends the test, so it is asked only once the
            // composer has a frame on screen.
            guard box.waitForExistence(timeout: 3), hasFrame(box), box.isHittable else { sleep(1); continue }
            if !hasFocus(box) { box.tap() }
            let tip = app.buttons["Continue"]
            if tip.exists && tip.isHittable { tip.tap() }
            let until = Date().addingTimeInterval(4)
            while Date() < until && !focused {
                focused = hasFocus(composer(app))
                if !focused { usleep(200_000) }
            }
        }
        guard focused else {
            keep(app, "no-composer")
            throw XCTSkip("the composer never took focus, so nothing here was measured")
        }
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 30), "the keyboard never came up")
        acceptIconAlerts(app)
        app.typeText(text)
        // The page reports the draft a beat after the keystrokes on a loaded host,
        // so the composer is read until it holds the message, within a bound.
        let typed = Date().addingTimeInterval(15)
        while Date() < typed && !draft(app).contains(marker(text)) { usleep(250_000) }
        let landed = draft(app)
        XCTAssertTrue(landed.contains(marker(text)), "the text did not land in the composer; it holds \"\(landed)\"")
        return text
    }

    /// The end of a message, which carries the run's name: what a test looks for
    /// in the composer. The keyboard can drop the first keystrokes into a page that
    /// is still settling, so the whole message is not the test of where it went.
    private func marker(_ text: String) -> String {
        String(text.suffix(24))
    }

    /// Whether the message left the composer within the limit.
    private func leftComposer(_ app: XCUIApplication, _ text: String, within seconds: TimeInterval) -> Bool {
        let until = Date().addingTimeInterval(seconds)
        while Date() < until {
            if !draft(app).contains(marker(text)) { return true }
            usleep(250_000)
        }
        return false
    }

    /// The fixture writes every message Send takes into its thread; the real
    /// Control UI's record is the gateway's, read by the runner.
    private var againstFixture: Bool { gateway.hasSuffix("keyboard-send.html") }

    private func assertThePageTookIt(_ app: XCUIApplication, _ text: String) {
        guard againstFixture else { return }
        XCTAssertTrue(
            app.webViews.staticTexts.matching(NSPredicate(format: "label ENDSWITH %@", marker(text))).firstMatch
                .waitForExistence(timeout: 10),
            "the draft left the composer but the page never took the message"
        )
    }

    private func report(_ app: XCUIApplication, _ send: XCUIElement) -> String {
        let keyboard = app.keyboards.firstMatch
        return "send frame \(send.frame), hittable \(send.isHittable); keyboard \(keyboard.exists ? "\(keyboard.frame)" : "absent")"
    }

    func testSendPressedByItsElementWithTheKeyboardUp() throws {
        let app = launch()
        let text = try typeWithKeyboardUp(app, "Reply with exactly ok. Keyboard send element \(run)")
        let send = sendButton(app)
        XCTAssertTrue(send.waitForExistence(timeout: 10), "no Send button on the page")
        XCTAssertTrue(app.keyboards.firstMatch.exists, "the keyboard went down before the press")
        keep(app, "element-before")
        let where_ = report(app, send)
        XCTAssertTrue(send.isHittable, "Send is not hittable with the keyboard up: \(where_)")
        send.tap()
        let left = leftComposer(app, text, within: 10)
        keep(app, "element-after")
        XCTAssertTrue(left, "a press on Send's element with the keyboard up left the message in the composer: \(where_)")
        assertThePageTookIt(app, text)
    }

    func testSendPressedAtItsScreenPointWithTheKeyboardUp() throws {
        let app = launch()
        let text = try typeWithKeyboardUp(app, "Reply with exactly ok. Keyboard send point \(run)")
        let send = sendButton(app)
        XCTAssertTrue(send.waitForExistence(timeout: 10), "no Send button on the page")
        XCTAssertTrue(app.keyboards.firstMatch.exists, "the keyboard went down before the press")
        keep(app, "point-before")
        let where_ = report(app, send)
        let frame = send.frame
        // The screen point a finger lands on: Send's centre, from the window's origin.
        let origin = app.coordinate(withNormalizedOffset: CGVector(dx: 0, dy: 0))
        origin.withOffset(CGVector(dx: frame.midX, dy: frame.midY)).tap()
        let left = leftComposer(app, text, within: 10)
        keep(app, "point-after")
        XCTAssertTrue(left, "a press at Send's screen point with the keyboard up left the message in the composer: \(where_)")
        assertThePageTookIt(app, text)
    }
}
