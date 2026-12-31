import XCTest

/// Pairing with a QR code on iOS (core/spec/pairing-code.json): the shared settings
/// page's Scan QR code opens the scanner, the camera reads a code, and the same
/// path a pasted code takes pairs with it. A simulator has no camera, so the camera
/// is the app's stub (`-claw-scan-stub`), which "sees" the payload handed to it in
/// `OPENCLAW_SEED_SCAN_PAYLOAD`; everything after the camera is the real app.
///
/// The refusal test always runs: an expired code is refused before anything is
/// contacted, in the spec's words. The pairing test is opt-in, like the other
/// fixture tests: it needs `CLAW_PAIRING_CODE_FIXTURE`, the URL of
/// Fixtures/pairing-code.html on a local server (xcodebuild forwards it with the
/// TEST_RUNNER_ prefix), and proves the scanned code adds that gateway and loads it
/// with the bootstrap token on the fragment and no gateway token.
/// `CLAW_PAIRING_CODE_SHOTS` names a directory the screenshots are also written to.
/// Every token here is made up and pairs nothing.
///
/// **What this cannot prove**: a real camera reading a real QR code. The decoding
/// of the printed code is proven in nucleoctl's own tests, and AVFoundation's QR
/// reader is the platform's.
@MainActor
final class PairingCodeScanUITests: XCTestCase {
    private var shots: URL?

    override func setUpWithError() throws {
        continueAfterFailure = true
        if let dir = ProcessInfo.processInfo.environment["CLAW_PAIRING_CODE_SHOTS"] {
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
        if let shots {
            try? image.pngRepresentation.write(to: shots.appendingPathComponent(name + ".png"))
        }
    }

    /// The spec's own words for an expired code, read from the repository's
    /// spec/pairing-code.json (found by walking up from this file), so the test
    /// asserts what the page must say rather than a copy of it.
    private func expiredWords() throws -> String {
        var directory = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        for _ in 0..<8 {
            let file = directory.appendingPathComponent("core/spec/pairing-code.json")
            if FileManager.default.fileExists(atPath: file.path) {
                let spec = try JSONSerialization.jsonObject(with: Data(contentsOf: file)) as? [String: Any]
                let errors = (spec?["copy"] as? [String: Any])?["errors"] as? [String: String]
                return try XCTUnwrap(errors?["expired"], "the spec has no words for an expired code")
            }
            directory.deleteLastPathComponent()
        }
        throw XCTSkip("no repository checkout above \(#filePath)")
    }

    /// A pairing code as the gateway writes one: base64url of its JSON.
    private func code(url: String, expiresAtMs: Int64) -> String {
        let json = "{\"url\":\"\(url)\",\"bootstrapToken\":\"Fake0SetupToken0For0UITests0123\",\"expiresAtMs\":\(expiresAtMs)}"
        return Data(json.utf8).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    private func launch(payload: String) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-claw-scan-stub", "-claw-settings-tab", "gateways"]
        app.launchEnvironment["OPENCLAW_SEED_SCAN_PAYLOAD"] = payload
        app.launch()
        return app
    }

    private func scan(_ app: XCUIApplication) {
        let button = app.webViews.buttons["Scan QR code"].firstMatch
        XCTAssertTrue(button.waitForExistence(timeout: 90), "the pairing group's Scan QR code never appeared")
        button.tap()
        XCTAssertTrue(
            app.staticTexts["pairing-scanner-title"].waitForExistence(timeout: 30),
            "the scanner screen never opened"
        )
        keep(app, "pairing-scanner")
    }

    func testAnExpiredScannedCodeIsRefusedInTheSpecWords() throws {
        _ = try expiredWords()
        let app = launch(payload: code(url: "wss://gateway.example.ts.net", expiresAtMs: 1_000))
        scan(app)
        let words = try expiredWords()
        let refusal = app.webViews.staticTexts.containing(NSPredicate(format: "label == %@", words)).firstMatch
        XCTAssertTrue(refusal.waitForExistence(timeout: 30), "the refusal never reached the page")
        keep(app, "pairing-expired")
    }

    func testAScannedCodeAddsItsGatewayAndHandsThePageTheTokenOnce() throws {
        guard let fixture = ProcessInfo.processInfo.environment["CLAW_PAIRING_CODE_FIXTURE"],
              var socket = URLComponents(string: fixture)
        else { throw XCTSkip("pairing code: needs CLAW_PAIRING_CODE_FIXTURE") }
        socket.scheme = socket.scheme == "https" ? "wss" : "ws"
        let later = Int64(Date().timeIntervalSince1970 * 1000) + 600_000
        let app = launch(payload: code(url: socket.string!, expiresAtMs: later))
        scan(app)
        let received = app.webViews.staticTexts["bootstrap token received"].firstMatch
        XCTAssertTrue(received.waitForExistence(timeout: 90), "the fixture page never received the bootstrap token")
        XCTAssertTrue(app.webViews.staticTexts["no gateway token"].exists, "a gateway token rode along with the code")
        keep(app, "pairing-paired")
    }
}
