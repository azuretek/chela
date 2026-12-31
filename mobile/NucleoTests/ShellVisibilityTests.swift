import XCTest
import WebKit
@testable import Nucleo

/// The app's half of telling the gateway nobody is looking: the event the page
/// hears, and the page's answer the app waits for before it lets go.
@MainActor
final class ShellVisibilityTests: XCTestCase {
    private func load(_ html: String) async -> WKWebView {
        let web = WKWebView()
        let loaded = expectation(description: "fixture loaded")
        let navigation = VisibilityFixtureNavigation(loaded)
        web.navigationDelegate = navigation
        web.loadHTMLString(html, baseURL: nil)
        await fulfillment(of: [loaded], timeout: 15)
        web.navigationDelegate = nil
        return web
    }

    private func report(_ page: GatewayPage, _ visible: Bool) async -> Bool {
        await withCheckedContinuation { done in
            page.reportVisibility(visible) { reported in done.resume(returning: reported) }
        }
    }

    /// A page that listens, as the Control UI does: it hears each change and
    /// hands back the promise of its report, which the app waits for.
    func testThePageHearsEachChangeAndTheAppWaitsForItsReport() async throws {
        let web = await load("""
        <script>
        window.heard = [];
        addEventListener("\(ShellVisibility.event)", function (event) {
          window.heard.push(event.detail.visible);
          event.detail.reported = new Promise(function (resolve) { setTimeout(function () { resolve(true); }, 50); });
        });
        </script>
        """)
        let page = GatewayPage()
        page.webView = web
        let hidden = await report(page, false)
        XCTAssertTrue(hidden)
        let shown = await report(page, true)
        XCTAssertTrue(shown)
        let heard = try await web.evaluateJavaScript("JSON.stringify(window.heard)")
        XCTAssertEqual(heard as? String, "[false,true]")
    }

    /// An older Control UI does not listen, and the app hears that at once.
    func testAPageThatDoesNotListenAnswersFalse() async {
        // GatewayPage holds its web view weakly, as the app's view tree owns it; so does this test.
        let web = await load("<p>older page</p>")
        let page = GatewayPage()
        page.webView = web
        let started = Date()
        let reported = await report(page, false)
        XCTAssertFalse(reported)
        XCTAssertLessThan(Date().timeIntervalSince(started), 2, "a page that does not listen is not waited for")
        withExtendedLifetime(web) {}
    }

    /// A report that never lands does not hold the app awake: the wait is bounded.
    func testAReportThatNeverLandsIsGivenUpOn() async {
        let web = await load("""
        <script>
        addEventListener("\(ShellVisibility.event)", function (event) { event.detail.reported = new Promise(function () {}); });
        </script>
        """)
        let page = GatewayPage()
        page.webView = web
        let started = Date()
        let reported = await report(page, false)
        let waited = Date().timeIntervalSince(started)
        XCTAssertFalse(reported)
        // It waited for the bound itself, not for an error, and no longer than the bound.
        let bound = Double(ShellVisibility.reportTimeoutMs) / 1000
        XCTAssertGreaterThanOrEqual(waited, bound - 0.5)
        XCTAssertLessThan(waited, bound + 5)
        withExtendedLifetime(web) {}
    }

    func testNoPageAnswersFalse() async {
        let reported = await report(GatewayPage(), false)
        XCTAssertFalse(reported)
    }
}

private final class VisibilityFixtureNavigation: NSObject, WKNavigationDelegate {
    private let loaded: XCTestExpectation
    init(_ loaded: XCTestExpectation) { self.loaded = loaded }
    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) { loaded.fulfill() }
}
