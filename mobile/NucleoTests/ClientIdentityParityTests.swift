import XCTest

@testable import Nucleo

final class ClientIdentityParityTests: XCTestCase {
    private struct FixtureCase: Decodable {
        let name: String
        let buildVersion: String
        let version: String
        let commit: String?
        let dirty: Bool
    }

    private struct Fixture: Decodable { let cases: [FixtureCase] }

    private struct SpecOnly: Decodable {
        let global: String
        let script: [String]
        let fields: [String]
    }

    private func repoSpecData() throws -> Data {
        try Data(contentsOf: try Fixtures.spec().appendingPathComponent("client-identity.json"))
    }

    func testTheBuildVersionSplitsTheWayTheDesktopSplitsIt() throws {
        let data = try Data(contentsOf: try Fixtures.fixtures().appendingPathComponent("client-identity.json"))
        let fixture = try JSONDecoder().decode(Fixture.self, from: data)
        XCTAssertFalse(fixture.cases.isEmpty, "the fixture has no cases, so this test would prove nothing")
        for c in fixture.cases {
            let parts = ClientIdentity.split(c.buildVersion)
            XCTAssertEqual(parts.version, c.version, c.name)
            XCTAssertEqual(parts.commit, c.commit, c.name)
            XCTAssertEqual(parts.dirty, c.dirty, c.name)
        }
    }

    func testTheInstalledScriptIsTheFileTheDesktopReads() throws {
        let spec = try JSONDecoder().decode(SpecOnly.self, from: try repoSpecData())
        XCTAssertEqual(ClientIdentity.source, spec.script.joined(separator: "\n"), "the script this app installs is not the one core/spec/client-identity.json owns")
        XCTAssertEqual(ClientIdentity.global, spec.global)
        let bundled = try XCTUnwrap(
            Bundle.main.url(forResource: "client-identity", withExtension: "json"),
            "the app did not bundle core/spec/client-identity.json, so it cannot publish its identity"
        )
        XCTAssertEqual(try Data(contentsOf: bundled), try repoSpecData(), "the bundled spec has diverged from the repo's")
    }

    func testThePublishedObjectCarriesTheSpecFields() throws {
        let spec = try JSONDecoder().decode(SpecOnly.self, from: try repoSpecData())
        let identity = ClientIdentity.identity(product: "Núcleo", client: "nucleo-mobile", buildVersion: "0.0.1-dev.440.eccfd0ca61")
        let data = try JSONEncoder().encode(identity)
        let object = try XCTUnwrap(try JSONSerialization.jsonObject(with: data) as? [String: Any])
        XCTAssertEqual(Set(object.keys), Set(spec.fields))
        XCTAssertEqual(object["version"] as? String, "0.0.1-dev.440")
        XCTAssertEqual(object["commit"] as? String, "eccfd0ca61")
        let release = try JSONEncoder().encode(ClientIdentity.identity(product: "Núcleo", client: "nucleo-mobile", buildVersion: "1.0.1"))
        let releaseObject = try XCTUnwrap(try JSONSerialization.jsonObject(with: release) as? [String: Any])
        XCTAssertTrue(releaseObject["commit"] is NSNull, "a release publishes commit as null, the shape the desktop publishes")
    }

    func testTheIdentityIsInstalledAtDocumentStart() throws {
        let webView = try String(
            contentsOf: try Fixtures.root().appendingPathComponent("mobile").appendingPathComponent("Nucleo").appendingPathComponent("WebView.swift"),
            encoding: .utf8
        )
        let installation = """
        source: ClientIdentity.installation(),
                    injectionTime: .atDocumentStart,
        """
        XCTAssertTrue(webView.contains(installation), "WebView does not install ClientIdentity.installation() at document start")
    }
}
