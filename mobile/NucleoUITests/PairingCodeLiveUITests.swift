import XCTest

/// A real pairing code pairs this app end to end and keeps it paired.
///
/// Scanned in the app (the camera stub reads the code from the environment), a
/// Núcleo app pairing code (device.pair.setupCode with bootstrapProfile
/// "control-ui") pairs a bounded device: chat, read, approvals and questions,
/// never operator.admin or operator.pairing. The first connect redeems the code;
/// every connect after it signs in with the device token the gateway issued. This
/// test pairs, then relaunches the app so the page connects again on that device
/// token, and asserts the chat composer comes back both times: a page that asks
/// for more than the device holds is answered "pairing required" on that second
/// connect and falls back to its token screen.
///
/// With CLAW_PAIRING_LIVE_UPGRADE_DIR set it also walks the upgrade: it presses
/// the page's "Request admin", writes "requested" into that directory, waits for
/// the runner to approve the request the way the owner's Devices page does and
/// write "approved", then relaunches and asserts the offer is gone because the
/// device now holds admin.
///
/// Opt-in, because it needs a live gateway and a code minted for this run:
/// skipped unless the runner is given CLAW_PAIRING_LIVE_CODE (xcodebuild forwards
/// it with the TEST_RUNNER_ prefix). The code pairs one device, once, within ten
/// minutes; the runner removes the device afterwards. README, "Pairing with a QR
/// code".
@MainActor
final class PairingCodeLiveUITests: XCTestCase {
    private var env: [String: String] { ProcessInfo.processInfo.environment }
    private var shots: URL? { env["CLAW_PAIRING_LIVE_SHOTS"].map { URL(fileURLWithPath: $0) } }
    private var upgradeDir: URL? {
        env["CLAW_PAIRING_LIVE_UPGRADE_DIR"].flatMap { $0.isEmpty ? nil : URL(fileURLWithPath: $0) }
    }

    override func setUpWithError() throws {
        continueAfterFailure = false
        guard !(env["CLAW_PAIRING_LIVE_CODE"] ?? "").isEmpty else {
            throw XCTSkip("live pairing: needs CLAW_PAIRING_LIVE_CODE")
        }
    }

    private func keep(_ app: XCUIApplication, _ name: String) {
        let image = app.screenshot()
        let attachment = XCTAttachment(screenshot: image)
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
        if let shots {
            try? FileManager.default.createDirectory(at: shots, withIntermediateDirectories: true)
            try? image.pngRepresentation.write(to: shots.appendingPathComponent(name + ".png"))
            try? app.debugDescription.write(
                to: shots.appendingPathComponent(name + "-tree.txt"), atomically: true, encoding: .utf8
            )
        }
    }

    private let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")

    /// iOS confirms the app's icon change with its own alert, which SpringBoard
    /// owns; it is accepted there, before the app is queried, so the alert is not
    /// what the test reads.
    private func acceptIconAlerts() {
        let alert = springboard.alerts.firstMatch
        if alert.exists, alert.buttons["OK"].firstMatch.exists { alert.buttons["OK"].firstMatch.tap() }
    }

    private func hasFrame(_ element: XCUIElement) -> Bool {
        let frame = element.frame
        return !frame.isEmpty && frame.minX.isFinite && frame.minY.isFinite
    }

    /// Whether the Control UI's chat composer is on screen within the limit: the
    /// page is connected and signed in. The pairing screen and the page's own
    /// token gate have no composer.
    private func composerAppears(_ app: XCUIApplication, within seconds: TimeInterval) -> Bool {
        let deadline = Date().addingTimeInterval(seconds)
        while Date() < deadline {
            acceptIconAlerts()
            let box = app.webViews.textViews["Chat composer"].firstMatch
            if box.waitForExistence(timeout: 3), hasFrame(box) { return true }
            sleep(2)
        }
        return false
    }

    /// The page's upgrade offer, "Request admin", found on screen or behind the
    /// navigation menu a phone-width page folds its sidebar into.
    private func requestAdmin(_ app: XCUIApplication) -> XCUIElement? {
        let offer = app.webViews.buttons["Request admin"].firstMatch
        if offer.waitForExistence(timeout: 5), hasFrame(offer) { return offer }
        let menu = app.webViews.buttons.matching(
            NSPredicate(format: "label CONTAINS[c] %@ OR label CONTAINS[c] %@ OR label CONTAINS[c] %@", "menu", "sidebar", "navigation")
        ).firstMatch
        if menu.exists, hasFrame(menu) { menu.tap() }
        // The footer identity control: a button in the open sidebar, an element of
        // another type on the collapsed phone rail, so it is found by its label.
        let prefix = "Identity and app menu for "
        let identity = app.webViews.descendants(matching: .any)
            .matching(NSPredicate(format: "label BEGINSWITH %@", prefix)).firstMatch
        guard identity.waitForExistence(timeout: 10), hasFrame(identity) else { return nil }
        // The menu's first row is the profile, labelled with the signed-in name the
        // control's own label carries before its status details.
        let name = String(identity.label.dropFirst(prefix.count).prefix { $0 != ":" })
        identity.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        let rows = app.webViews.descendants(matching: .any)
            .matching(NSPredicate(format: "label == %@ AND NOT (label BEGINSWITH %@)", name, prefix))
        let opened = Date().addingTimeInterval(10)
        while Date() < opened, rows.count == 0 { sleep(1) }
        guard rows.count > 0 else { return nil }
        rows.element(boundBy: rows.count - 1).tap()
        // The offer sits low on the Profile page, where the docked composer can
        // cover it, so it is scrolled into the upper part of the screen first.
        let limit = app.windows.firstMatch.frame.height * 0.7
        let deadline = Date().addingTimeInterval(30)
        while Date() < deadline {
            if offer.exists, offer.isHittable, offer.frame.maxY < limit { return offer }
            app.webViews.firstMatch.swipeUp(velocity: .slow)
        }
        return offer.exists && offer.isHittable ? offer : nil
    }

    private func waitForFile(_ url: URL, within seconds: TimeInterval) -> Bool {
        let deadline = Date().addingTimeInterval(seconds)
        while Date() < deadline {
            if FileManager.default.fileExists(atPath: url.path) { return true }
            sleep(2)
        }
        return false
    }

    func testAScannedCodePairsAndTheDeviceStaysSignedInAfterARelaunch() throws {
        let app = XCUIApplication()
        app.launchArguments = ["-claw-scan-stub", "-claw-settings-tab", "gateways"]
        app.launchEnvironment["OPENCLAW_SEED_SCAN_PAYLOAD"] = env["CLAW_PAIRING_LIVE_CODE"]
        app.launch()
        acceptIconAlerts()

        let scan = app.webViews.buttons["Scan QR code"].firstMatch
        XCTAssertTrue(scan.waitForExistence(timeout: 90), "the pairing group's Scan QR code never appeared")
        scan.tap()
        let paired = composerAppears(app, within: 240)
        keep(app, "live-paired")
        XCTAssertTrue(paired, "the scanned code never brought up the chat composer")

        // A relaunch connects the page again, this time on the device token the
        // gateway issued when the code was redeemed.
        app.terminate()
        let again = XCUIApplication()
        again.launch()
        let signedIn = composerAppears(again, within: 180)
        keep(again, "live-relaunched")
        XCTAssertTrue(signedIn, "after a relaunch the paired device was not signed in")

        guard let dir = upgradeDir else { return }
        let offer = requestAdmin(again)
        keep(again, "live-upgrade-offer")
        let button = try XCTUnwrap(offer, "a device paired with a code was not offered Request admin")
        button.tap()
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        try "requested".write(to: dir.appendingPathComponent("requested"), atomically: true, encoding: .utf8)
        XCTAssertTrue(waitForFile(dir.appendingPathComponent("approved"), within: 300), "the upgrade was never approved")
        // The page hears the approval, stores the wider device token and
        // reconnects on its own; the offer leaves once it holds admin.
        let gone = NSPredicate(format: "exists == false")
        let left = XCTNSPredicateExpectation(predicate: gone, object: again.webViews.buttons["Request admin"].firstMatch)
        _ = XCTWaiter().wait(for: [left], timeout: 90)
        keep(again, "live-upgrade-approved")

        again.terminate()
        let upgraded = XCUIApplication()
        upgraded.launch()
        acceptIconAlerts()
        // The relaunch may reopen chat or the Profile page the test left: either is
        // the Control UI signed in, which is what the wider device token must give.
        let admin = upgraded.webViews.staticTexts["You have admin access."].firstMatch
        let signedInAgain = composerAppears(upgraded, within: 180) || admin.exists
        keep(upgraded, "live-upgraded-relaunched")
        XCTAssertTrue(signedInAgain, "after the approved upgrade the relaunched page was not signed in")
        let stillOffered = upgraded.webViews.buttons["Request admin"].firstMatch.waitForExistence(timeout: 10)
        keep(upgraded, "live-upgraded")
        XCTAssertFalse(stillOffered, "after the approved upgrade the page still offers Request admin")
    }
}
