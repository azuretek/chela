import UIKit
import WebKit
import XCTest
@testable import Nucleo

/// The gateway web view drops iOS's form accessory bar (previous, next, Done) from
/// its own content view, and only from it (`FormAccessory`). The keyboard itself is
/// held by FormAccessoryUITests on a simulator; this holds the scope.
@MainActor
final class FormAccessoryTests: XCTestCase {
    private func window(with views: [WKWebView]) -> UIWindow {
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 390, height: 844))
        views.forEach(window.addSubview)
        window.makeKeyAndVisible()
        return window
    }

    func testAGatewayWebViewInstallsTheReplacement() throws {
        let gateway = GatewayWebView(frame: .zero, configuration: WKWebViewConfiguration())
        let window = window(with: [gateway])
        defer { window.isHidden = true }
        XCTAssertTrue(FormAccessory.isInstalled)
        let content = try XCTUnwrap(FormAccessory.contentView(of: gateway), "no WebKit content view")
        XCTAssertTrue(FormAccessory.dropsBar(for: content))
        XCTAssertNil(content.inputAccessoryView)
    }

    func testAnotherWebViewKeepsWebKitsAnswer() throws {
        let gateway = GatewayWebView(frame: .zero, configuration: WKWebViewConfiguration())
        let other = WKWebView(frame: .zero, configuration: WKWebViewConfiguration())
        let window = window(with: [gateway, other])
        defer { window.isHidden = true }
        let content = try XCTUnwrap(FormAccessory.contentView(of: other))
        XCTAssertFalse(FormAccessory.dropsBar(for: content))
        XCTAssertTrue(type(of: content) == NSClassFromString(FormAccessory.contentViewClassName),
                      "the other web view's content view changed class")
    }

    func testInstallingTwiceKeepsWebKitsOriginal() {
        FormAccessory.install()
        let first = FormAccessory.original
        FormAccessory.install()
        XCTAssertNotNil(first)
        XCTAssertEqual(first, FormAccessory.original)
    }
}
