import XCTest

@testable import Nucleo

/// The iOS port of the update prompt's rule, asserted against the golden pairs
/// `core/test/client-support.test.js` and `ClientSupportParityTest.kt` read, and the
/// bridge that puts the prompt on this app's banner.
@MainActor
final class ClientSupportParityTests: XCTestCase {
    private struct Spec: Decodable {
        let script: [String]
        let messageName: String
        let notice: Notice
        struct Notice: Decodable {
            let message: String
            let detail: String
        }
    }

    private func repoSpec() throws -> Data {
        try Data(contentsOf: try Fixtures.spec().appendingPathComponent("client-support.json"))
    }

    private func cases() throws -> [[String: Any]] {
        let data = try Data(contentsOf: try Fixtures.fixtures().appendingPathComponent("client-support.json"))
        let root = try XCTUnwrap(try JSONSerialization.jsonObject(with: data) as? [String: Any])
        return try XCTUnwrap(root["cases"] as? [[String: Any]])
    }

    private func spec() throws -> ClientSupport.Spec {
        try XCTUnwrap(ClientSupport.bundled, "client-support.json is not bundled: project.yml has to copy it in")
    }

    func testTheBundledSpecIsTheFileTheDesktopReads() throws {
        XCTAssertEqual(try spec(), try JSONDecoder().decode(ClientSupport.Spec.self, from: try repoSpec()))
        let repo = try JSONDecoder().decode(Spec.self, from: try repoSpec())
        XCTAssertEqual(ClientSupportBridge.script, repo.script.joined(separator: "\n"), "the script this app installs is not the one core/spec/client-support.json owns")
        XCTAssertEqual(ClientSupportBridge.messageName, repo.messageName)
    }

    func testEveryCaseReadsAndDecidesTheWayTheDesktopDoes() throws {
        let spec = try spec()
        let repo = try JSONDecoder().decode(Spec.self, from: try repoSpec())
        let all = try cases()
        XCTAssertGreaterThanOrEqual(all.count, 18, "the fixture lost its cases, so this test would prove less")
        for c in all {
            let name = try XCTUnwrap(c["name"] as? String)
            let support = ClientSupport.read(c["body"], spec: spec)
            if let want = c["support"] as? [String: Any] {
                let got = try XCTUnwrap(support, name)
                XCTAssertEqual(got.id, want["id"] as? String, name)
                XCTAssertEqual(got.minVersion, want["minVersion"] as? String, name)
                XCTAssertEqual(got.capabilities, want["capabilities"] as? [String], name)
                XCTAssertEqual(got.installUrl, want["installUrl"] as? String, name)
                XCTAssertEqual(got.releasesUrl, want["releasesUrl"] as? String, name)
            } else {
                XCTAssertNil(support, name)
            }
            let current = try XCTUnwrap(c["current"] as? String, name)
            let platform = try XCTUnwrap(c["platform"] as? String, name)
            let prompt = ClientSupport.prompt(current: current, support: support, platform: platform, spec: spec)
            guard let want = c["prompt"] as? [String: Any] else {
                XCTAssertNil(prompt, name)
                continue
            }
            let got = try XCTUnwrap(prompt, name)
            let minimum = try XCTUnwrap(want["minimum"] as? String)
            let named = try XCTUnwrap(want["current"] as? String)
            XCTAssertEqual(got.url, want["url"] as? String, name)
            XCTAssertEqual(got.id, spec.notice.id, name)
            XCTAssertEqual(got.tone, spec.notice.tone, name)
            let fill = { (template: String) in
                template.replacingOccurrences(of: "{app}", with: Naming.product + " app")
                    .replacingOccurrences(of: "{current}", with: named)
                    .replacingOccurrences(of: "{minimum}", with: minimum)
            }
            XCTAssertEqual(got.message, fill(repo.notice.message), name)
            XCTAssertEqual(got.detail, fill(repo.notice.detail), name)
            XCTAssertEqual(got.raise.action, NoticeAction(label: spec.notice.actionLabel, command: spec.notice.command), name)
        }
    }

    func testTheBridgePutsThePromptOnTheBannerAndTakesItDown() throws {
        let spec = try spec()
        let board = NoticeBoard()
        func shown() -> Notice? { board.all.first { $0.id == spec.notice.id } }
        let bridge = ClientSupportBridge()
        bridge.board = board
        let entry: [String: Any] = [
            "id": "nucleo-mobile", "minVersion": "0.0.1-dev.443", "capabilities": ["gateway-identity"],
            "installUrl": "https://nucleo.azuretek.com/clients",
            "releasesUrl": "https://github.com/azuretek/nucleo-client/releases",
        ]
        bridge.apply(["type": "support", "support": entry], origin: "https://gw.example", current: "0.0.1-dev.440")
        let notice = try XCTUnwrap(shown(), "a build below the minimum raises the prompt")
        XCTAssertEqual(notice.action?.command, ClientSupportBridge.command)
        XCTAssertEqual(bridge.shown?.url.absoluteString, "https://nucleo.azuretek.com/clients", "an iPhone opens the install page")

        bridge.forget(unless: "https://gw.example")
        XCTAssertNotNil(shown(), "the gateway that raised it keeps it")
        bridge.apply(["type": "support", "support": NSNull()], origin: "https://gw.example", current: "0.0.1-dev.440")
        XCTAssertNil(shown(), "a publish with no entry takes it down")
        XCTAssertNil(bridge.shown)

        bridge.apply(["type": "support", "support": entry], origin: "https://gw.example", current: "0.0.1-dev.440")
        bridge.forget(unless: "https://other.example")
        XCTAssertNil(shown(), "another gateway takes it down")
    }
}
