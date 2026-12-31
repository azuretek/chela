import UIKit
import WebKit
import XCTest

@testable import Nucleo

/// Parity with `core/spec/selection-menu.json`, the one owner of the script that
/// reports the page's selection and of the cases that decide when iOS's own edit
/// menu is held back. `core/test/selection-menu.test.js` and Android's
/// `SelectionMenuParityTest` answer the same cases.
@MainActor
final class SelectionMenuParityTests: XCTestCase {
    private struct SpecOnly: Decodable {
        let messageName: String
        let toolbarMarker: String
        let script: [String]
        let cases: [SelectionMenu.Case]
    }

    private func repoSpecData() throws -> Data {
        try Data(contentsOf: Fixtures.spec().appendingPathComponent("selection-menu.json"))
    }

    private func repoSpec() throws -> SpecOnly {
        try JSONDecoder().decode(SpecOnly.self, from: repoSpecData())
    }

    func testTheInstalledScriptIsTheFileAndroidInstalls() throws {
        let spec = try repoSpec()
        XCTAssertFalse(spec.script.isEmpty)
        XCTAssertEqual(SelectionMenu.script, spec.script.joined(separator: "\n"))
        XCTAssertEqual(SelectionMenu.messageName, spec.messageName)
        XCTAssertEqual(SelectionMenu.toolbarMarker, spec.toolbarMarker)
        XCTAssertTrue(SelectionMenu.script.contains("'\(spec.messageName)'"), "the script posts under the spec's name")
        let bundled = try XCTUnwrap(Bundle.main.url(forResource: "selection-menu", withExtension: "json"))
        XCTAssertEqual(try Data(contentsOf: bundled), try repoSpecData(), "the bundled spec has diverged from the repo's")
    }

    func testEveryCaseIsAnsweredTheWayTheSpecSays() throws {
        let cases = try repoSpec().cases
        XCTAssertGreaterThanOrEqual(cases.count, 5)
        for item in cases {
            XCTAssertEqual(SelectionMenu.systemMenuAllowed(item.report), item.systemMenu, item.name)
        }
    }

    func testTheWebViewHoldsBackItsMenuExactlyWhenTheCasesSay() throws {
        let plain = WKWebView(frame: .zero)
        let actions = [
            #selector(UIResponderStandardEditActions.copy(_:)),
            #selector(UIResponderStandardEditActions.paste(_:)),
            #selector(UIResponderStandardEditActions.selectAll(_:)),
            NSSelectorFromString("_lookup:"),
            NSSelectorFromString("_translate:"),
            NSSelectorFromString("_share:"),
        ]
        for item in try repoSpec().cases {
            let webView = GatewayWebView(frame: .zero)
            webView.selectionReport = item.report
            XCTAssertEqual(webView.suppressesSystemMenu, !item.systemMenu, item.name)
            for action in actions {
                let expected = item.systemMenu ? plain.canPerformAction(action, withSender: nil) : false
                XCTAssertEqual(
                    webView.canPerformAction(action, withSender: nil), expected,
                    "\(item.name): \(NSStringFromSelector(action))"
                )
            }
        }
    }

    func testOnlyTheGatewayPagesMainFrameMayHideTheMenu() throws {
        let shown = try XCTUnwrap(URL(string: "https://gateway.example.test/chat/main"))
        XCTAssertTrue(SelectionMenu.accepts(isMainFrame: true, origin: "https://gateway.example.test", shown: shown))
        // An embedded frame of the Gateway page, such as a rendered artifact or a plugin view.
        XCTAssertFalse(SelectionMenu.accepts(isMainFrame: false, origin: "https://gateway.example.test", shown: shown))
        // A page from another origin, in the main frame or embedded.
        XCTAssertFalse(SelectionMenu.accepts(isMainFrame: true, origin: "https://pages.example.net", shown: shown))
        XCTAssertFalse(SelectionMenu.accepts(isMainFrame: true, origin: "https://gateway.example.test:8443", shown: shown))
        XCTAssertFalse(SelectionMenu.accepts(isMainFrame: true, origin: nil, shown: shown))
        // Nothing shown yet: nobody may hide the menu.
        XCTAssertFalse(SelectionMenu.accepts(isMainFrame: true, origin: "https://gateway.example.test", shown: nil))
        // The default port is the same origin, as Settings compares it.
        let explicit = try XCTUnwrap(URL(string: "https://gateway.example.test:443/chat"))
        XCTAssertTrue(SelectionMenu.accepts(isMainFrame: true, origin: "https://gateway.example.test", shown: explicit))
    }

    func testAReportFromAnotherFrameLeavesTheMenuAlone() {
        let webView = GatewayWebView(frame: .zero)
        let bridge = SelectionMenuBridge()
        bridge.webView = webView
        // The web view shows no Gateway page yet, so no sender is its own page.
        bridge.receive(["editable": false, "toolbar": true], isMainFrame: false, origin: "https://pages.example.net")
        XCTAssertNil(webView.selectionReport)
        XCTAssertFalse(webView.suppressesSystemMenu)
    }

    func testTheMenusStandardCopyIsHeldBackToo() {
        // The edit menu's standard Copy is a UIKeyCommand, so an exception for key
        // commands left Copy on screen next to the page's own.
        let webView = GatewayWebView(frame: .zero)
        webView.selectionReport = SelectionMenu.Report(editable: false, toolbar: true)
        let copy = #selector(UIResponderStandardEditActions.copy(_:))
        let command = UIKeyCommand(input: "c", modifierFlags: .command, action: copy)
        XCTAssertFalse(webView.canPerformAction(copy, withSender: command))
    }

    func testOnlyTheEditMenuIsEmptiedAndOnlyWhileTheCasesSaySo() throws {
        for item in try repoSpec().cases {
            let webView = GatewayWebView(frame: .zero)
            webView.selectionReport = item.report
            XCTAssertEqual(webView.emptiesMenu(for: .context), !item.systemMenu, item.name)
            XCTAssertFalse(webView.emptiesMenu(for: .main), "\(item.name): the app's main menu is never touched")
        }
    }

    func testTheBridgeReadsOnlyAWellFormedReport() {
        XCTAssertEqual(
            SelectionMenu.report(from: ["editable": false, "toolbar": true]),
            SelectionMenu.Report(editable: false, toolbar: true)
        )
        XCTAssertNil(SelectionMenu.report(from: ["editable": "no"]))
        XCTAssertNil(SelectionMenu.report(from: "toolbar"))
    }
}
