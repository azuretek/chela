import XCTest

/// What the page hears when the app leaves the screen, against a marker page that
/// writes every event down with its time. It answers two questions about the
/// web view: whether WebKit tells the page itself (`visibilitychange`, `pagehide`,
/// `freeze`) while the app is away, and whether the app's own signal
/// (`ShellVisibility`) reaches it then. Only the second is asserted: it is what
/// the gateway relies on. The first is recorded in the test's log and attachment.
///
/// Opt-in, because it needs the fixture served: skipped unless the runner is given
/// CLAW_VISIBILITY_FIXTURE, the full URL of Fixtures/background-visibility.html on a
/// loopback server (xcodebuild forwards it with the TEST_RUNNER_ prefix).
@MainActor
final class BackgroundVisibilityUITests: XCTestCase {
    private func millis() -> Double { Date().timeIntervalSince1970 * 1000 }

    private func entries(_ label: String) -> [(name: String, at: Double)] {
        label.dropFirst("LOG:".count).split(separator: " ").compactMap { part in
            let pieces = part.split(separator: "@")
            guard pieces.count == 2, let at = Double(pieces[1]) else { return nil }
            return (String(pieces[0]), at)
        }
    }

    func testLeavingTheAppTellsThePageItIsHidden() throws {
        guard let url = ProcessInfo.processInfo.environment["CLAW_VISIBILITY_FIXTURE"] else {
            throw XCTSkip("needs the background-visibility fixture served")
        }
        // WebKit AX descendants live in another process and cannot be filtered remotely.
        UserDefaults.standard.set(true, forKey: "XCTDisableRemoteQueryEvaluation")
        defer { UserDefaults.standard.removeObject(forKey: "XCTDisableRemoteQueryEvaluation") }
        let app = XCUIApplication()
        app.launchArguments = ["-claw-gateway-url", url]
        // Synthetic credential only for the loopback marker fixture; never accepted by a real gateway.
        app.launchEnvironment["OPENCLAW_SEED_TOKEN"] = "fixture-only-not-a-credential"
        app.launch()
        continueAfterFailure = false
        let log = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "LOG:")).firstMatch
        XCTAssertTrue(log.waitForExistence(timeout: 90), "the marker fixture never appeared")

        let left = millis()
        XCUIDevice.shared.press(.home)
        XCTAssertTrue(app.wait(for: .runningBackground, timeout: 15))
        // Away long enough for iOS to suspend the app, as a locked phone is.
        sleep(8)
        let returned = millis()
        app.activate()
        let back = app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "shell:visible")).firstMatch
        XCTAssertTrue(back.waitForExistence(timeout: 30), "the page never heard the app come back")

        let heard = entries(back.label)
        let away = heard.filter { $0.at >= left && $0.at < returned }.map(\.name)
        let report = "away=\(away) all=\(heard.map { "\($0.name)+\(Int($0.at - left))ms" })"
        NSLog("[claw] background visibility: %@", report)
        let attachment = XCTAttachment(string: report)
        attachment.name = "background-visibility"
        attachment.lifetime = .keepAlways
        add(attachment)
        XCTAssertTrue(away.contains("shell:hidden"), "the app's own signal did not reach the page while it was away: \(report)")
    }
}
