import XCTest

@testable import Nucleo

/// The pairing code reader, against the golden cases `core/test/pairing-code.test.js`
/// runs `core/pairing-code.js` against, read from `core/fixtures/pairing-code.json`.
@MainActor
final class PairingCodeParityTests: XCTestCase {
    private struct Fixture: Decodable {
        let nowMs: Int64
        let cases: [Case]
    }

    private struct Case: Decodable {
        let name: String
        let input: String
        let expect: Expect
    }

    private struct Expect: Decodable {
        let ok: Bool
        let gatewayUrl: String?
        let bootstrapToken: String?
        let expiresAtMs: Int64?
        let reason: String?
    }

    func testReadReproducesEveryFixture() throws {
        let fixture: Fixture = try Fixtures.load("pairing-code")
        XCTAssertGreaterThanOrEqual(fixture.cases.count, 15, "the fixture has too few cases to prove anything")
        for c in fixture.cases {
            let expected: PairingCode.Reading = c.expect.ok
                ? .ok(
                    gatewayUrl: c.expect.gatewayUrl ?? "",
                    bootstrapToken: c.expect.bootstrapToken ?? "",
                    expiresAtMs: c.expect.expiresAtMs
                )
                : .refused(reason: c.expect.reason ?? "")
            XCTAssertEqual(PairingCode.read(c.input, nowMs: fixture.nowMs), expected, c.name)
        }
    }

    func testTheSpecWasBundledAndRead() throws {
        let repository: PairingCode.Spec = try Fixtures.loadSpec("pairing-code")
        let bundled = PairingCode.spec
        XCTAssertEqual(bundled.linkPrefix, repository.linkPrefix)
        XCTAssertEqual(bundled.codePattern, repository.codePattern)
        XCTAssertEqual(bundled.tokenPattern, repository.tokenPattern)
        XCTAssertEqual(bundled.schemes, repository.schemes)
        XCTAssertEqual(bundled.copy.errors, repository.copy.errors)
        XCTAssertEqual(PairingCode.copyObject()["scan"] as? String, repository.copy.scan, "the page is handed the spec's own words")
    }

    func testARefusalSaysWhyInTheSpecWords() {
        XCTAssertEqual(PairingCode.message("expired"), PairingCode.spec.copy.errors["expired"])
        XCTAssertEqual(PairingCode.message("not-a-reason"), PairingCode.spec.copy.errors["invalid"])
    }

    func testTheTokenIsHandedToOneLoadOfItsOwnGatewayOnce() {
        let url = URL(string: "https://gateway.example.ts.net/")!
        PairingCodeHandoff.put("g1", token: "Fake0SetupToken0For0Tests", expiresAtMs: nil)
        XCTAssertEqual(WebView.loadURL(url, gatewayId: "g2"), url, "another gateway never gets it")
        let first = WebView.loadURL(url, gatewayId: "g1")
        XCTAssertEqual(first.absoluteString, "https://gateway.example.ts.net/#bootstrapToken=Fake0SetupToken0For0Tests")
        XCTAssertEqual(WebView.loadURL(url, gatewayId: "g1"), url, "a second load never carries it")
        PairingCodeHandoff.put("g1", token: "Fake0SetupToken0For0Tests", expiresAtMs: 1)
        XCTAssertNil(PairingCodeHandoff.take("g1"), "an expired code is not handed over")
    }

    func testACodeForAGatewayAlreadyListedPicksIt() {
        let url = URL(string: "https://gateway.example.ts.net")!
        XCTAssertTrue(SettingsHost.sameAddress(url, "https://gateway.example.ts.net/"))
        XCTAssertFalse(SettingsHost.sameAddress(url, "https://other.example.ts.net/"))
        XCTAssertFalse(SettingsHost.sameAddress(url, "http://gateway.example.ts.net/"))
    }

    func testTheScanStubIsInertWithoutItsArgument() {
        XCTAssertNil(StubPairingCamera.fromLaunch(arguments: ["Nucleo"], environment: ["OPENCLAW_SEED_SCAN_PAYLOAD": "x"]))
        XCTAssertNotNil(StubPairingCamera.fromLaunch(arguments: ["Nucleo", "-claw-scan-stub"], environment: [:]))
    }
}
