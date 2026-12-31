import XCTest

/// The keyboard over the gateway page carries no form accessory bar: no previous
/// and next arrows and no Done button above the keys, the way a native composer's
/// keyboard looks. WebKit attaches that bar to every focused field of a web page
/// unless its host says otherwise (`GatewayWebView`, `FormAccessory`). A press on
/// the page's own Send button while the keyboard is up must still reach the page.
///
/// Opt-in: skipped unless the runner is given `CLAW_FORM_ACCESSORY_FIXTURE`, the
/// URL of Fixtures/form-accessory.html on a local server (xcodebuild forwards it
/// with the TEST_RUNNER_ prefix). `CLAW_FORM_ACCESSORY_SHOTS` names a directory the
/// screenshot and the accessibility tree are also written to. No gateway and no
/// credential: the token seeded is a placeholder the fixture never reads.
///
/// **What this cannot prove**: a physical phone. The simulator's keyboard draws the
/// same input accessory view on the same SDK.
@MainActor
final class FormAccessoryUITests: XCTestCase {
    private var fixture: String!
    private var shots: URL?

    override func setUpWithError() throws {
        continueAfterFailure = true
        let env = ProcessInfo.processInfo.environment
        guard let fixture = env["CLAW_FORM_ACCESSORY_FIXTURE"] else {
            throw XCTSkip("form accessory: needs CLAW_FORM_ACCESSORY_FIXTURE")
        }
        self.fixture = fixture
        if let dir = env["CLAW_FORM_ACCESSORY_SHOTS"] {
            shots = URL(fileURLWithPath: dir)
            try? FileManager.default.createDirectory(at: shots!, withIntermediateDirectories: true)
        }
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
            try? image.pngRepresentation.write(to: shots.appendingPathComponent(name + ".png"))
            try? tree.write(to: shots.appendingPathComponent(name + "-tree.txt"), atomically: true, encoding: .utf8)
        }
    }

    /// The bar's controls. The fixture has no control of its own with these names,
    /// so any of them on screen belongs to the keyboard.
    private func accessoryControls(_ app: XCUIApplication) -> [String] {
        let names = NSPredicate(format: "label IN %@", ["Previous", "Next", "Done"])
        return app.buttons.matching(names).allElementsBoundByIndex.filter(\.exists).map(\.label)
    }

    func testAFocusedFieldShowsTheKeyboardWithoutTheFormAccessoryBar() throws {
        let app = XCUIApplication()
        app.launchArguments = ["-claw-gateway-url", fixture]
        app.launchEnvironment["OPENCLAW_SEED_TOKEN"] = "fixture-placeholder-not-a-credential"
        app.launch()

        let message = app.webViews.textViews["Message"].firstMatch
        XCTAssertTrue(message.waitForExistence(timeout: 90), "the fixture's message field never appeared")
        message.tap()
        // The keyboard's one-time slide-to-type tip covers the page on a fresh
        // simulator; it is dismissed the way a person dismisses it.
        let tip = app.buttons["Continue"]
        if tip.waitForExistence(timeout: 3) && tip.isHittable { tip.tap() }
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 30), "the keyboard never came up")
        message.typeText("hello")
        keep(app, "keyboard-open")

        let controls = accessoryControls(app)
        XCTAssertTrue(
            controls.isEmpty,
            "the keyboard carries the form accessory bar: \(controls)"
        )

        let send = app.webViews.buttons["Send"].firstMatch
        XCTAssertTrue(send.isHittable, "Send is covered while the keyboard is up")
        send.tap()
        XCTAssertTrue(
            app.webViews.staticTexts["Sent 1"].waitForExistence(timeout: 10),
            "a press on Send with the keyboard up never reached the page"
        )
        keep(app, "after-send")
    }
}
