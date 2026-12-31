import Foundation
import XCTest

@testable import Nucleo

/// The registration this phone hands the gateway page names its app, by the rule
/// core/test/client-identity.test.js and the Android PushRegistrationParityTest
/// assert against the same file, core/fixtures/push-registration.json.
final class PushRegistrationParityTests: XCTestCase {
    private struct Facts: Decodable {
        let product: String
        let client: String
        let buildVersion: String
    }

    private struct ClientCase: Decodable {
        let name: String
        let identity: Facts
        let client: [String: String]
    }

    private struct RegistrationCase: Decodable {
        let name: String
        let platform: String
        let token: String
        let key: String
        let acceptsClear: Bool
        let identity: Facts
        let registration: Registration
    }

    private struct Registration: Decodable, Equatable {
        let token: String
        let platform: String
        let key: String
        let accepts: [String]?
        let client: [String: String]
    }

    private struct Fixture: Decodable {
        let clients: [ClientCase]
        let registrations: [RegistrationCase]
    }

    private func identity(_ facts: Facts) -> ClientIdentity.Identity {
        ClientIdentity.identity(product: facts.product, client: facts.client, buildVersion: facts.buildVersion)
    }

    func testTheAppIsNamedByItsIdProductAndVersionTheWayTheDesktopNamesIt() throws {
        let fixture = try Fixtures.load("push-registration", as: Fixture.self)
        XCTAssertFalse(fixture.clients.isEmpty, "the fixture has no cases, so this test would prove nothing")
        for c in fixture.clients {
            XCTAssertEqual(ClientIdentity.registrationClient(identity(c.identity)), c.client, c.name)
        }
    }

    func testEveryIPhoneRegistrationIsTheOneTheFixtureNames() throws {
        let fixture = try Fixtures.load("push-registration", as: Fixture.self)
        let cases = fixture.registrations.filter { $0.platform == "ios" }
        XCTAssertFalse(cases.isEmpty, "the fixture has no iPhone registration, so this test would prove nothing")
        for c in cases {
            let body = Push.registrationBody(token: c.token, key: c.key, acceptsClear: c.acceptsClear, client: ClientIdentity.registrationClient(identity(c.identity)))
            let data = try JSONSerialization.data(withJSONObject: body)
            XCTAssertEqual(try JSONDecoder().decode(Registration.self, from: data), c.registration, c.name)
            XCTAssertEqual(Set(body.keys), Set(c.registration.accepts == nil ? ["token", "platform", "key", "client"] : ["token", "platform", "key", "accepts", "client"]), c.name + ": nothing else is handed over")
        }
    }

    func testThisAppNamesItselfByItsOwnIdentity() {
        let current = ClientIdentity.current
        XCTAssertEqual(ClientIdentity.registrationClient(), ["id": current.client, "product": current.product, "version": current.version])
    }
}
