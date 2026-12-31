import WebKit
import XCTest

@testable import Nucleo

/// The ninth and tenth rules in core/ui/CONVENTIONS.md, measured on the pages this
/// client renders: no surface scrolls sideways, and no fixed box clips the text it
/// holds, at reading scale 1 and 1.5, at a phone's width and a narrower one.
///
/// The desktop measures the same pages in desktop/scripts/prove-settings-overflow.mjs
/// and prove-about-overflow.mjs, with the worst case that was reported: a dev build
/// line and a long gateway address, near-unbreakable strings that set a min-content
/// width wider than the card. Here the pages are the bundled ones, loaded with this
/// client's own hosts (`SettingsHost`, `AboutHost`) the way `AboutLayoutTests` loads
/// About, so the native-sheet layout the phone draws is the one measured. Settings
/// lists a gateway with a long tailnet address from a store of the test's own; About's
/// answer is the host's own with the desktop harness's worst-case build line and a
/// gateway whose version is one long string, because a unit test has no gateway page
/// to read one off. Android's DesignRulesTest measures the same two rules on a device.
@MainActor
final class SurfaceLayoutTests: XCTestCase {
    private var suiteName = ""
    private var defaults: UserDefaults!

    override func setUp() {
        super.setUp()
        suiteName = "claw.tests.surface-layout.\(UUID().uuidString)"
        defaults = UserDefaults(suiteName: suiteName)
    }

    override func tearDown() {
        defaults.removePersistentDomain(forName: suiteName)
        super.tearDown()
    }

    /// A long, near-unbreakable string: the trap the ninth rule names.
    private static let unbroken = "0.0.1-dev.291.810552323b9be44ce0d53dcf98897c0c7c6abef25c45308117-dirty+built.2026-12-20T03:34:00Z"

    /// What the desktop harnesses measure, on the page as drawn. Worst offenders are
    /// named, so a failure says where.
    private static let layout = """
    (function () {
      var de = document.documentElement;
      var vw = de.clientWidth;
      var over = [];
      var clipped = [];
      var sideways = [];
      var all = document.querySelectorAll('body *');
      for (var i = 0; i < all.length; i += 1) {
        var el = all[i];
        if (!el.getClientRects().length) { continue; }
        var style = getComputedStyle(el);
        if (style.visibility === 'hidden') { continue; }
        var name = (el.id ? '#' + el.id : el.tagName.toLowerCase()) + (typeof el.className === 'string' && el.className ? '.' + el.className.trim().split(/\\s+/)[0] : '');
        var rect = el.getBoundingClientRect();
        if (rect.right > vw + 0.5) { over.push(name + ' to ' + Math.round(rect.right)); }
        if ((style.overflowX === 'auto' || style.overflowX === 'scroll') && el.scrollWidth > el.clientWidth + 1) { sideways.push(name + ' by ' + (el.scrollWidth - el.clientWidth)); }
        var own = false;
        for (var n = el.firstChild; n; n = n.nextSibling) { if (n.nodeType === 3 && n.textContent.trim()) { own = true; break; } }
        var boxed = style.overflowY === 'hidden' || style.overflowY === 'clip' || el.classList.contains('result');
        if (own && boxed && el.clientHeight > 0 && el.scrollHeight > el.clientHeight + 1) { clipped.push(name + ' ' + el.clientHeight + ' < ' + el.scrollHeight); }
      }
      return JSON.stringify({ viewport: vw, doc: de.scrollWidth - de.clientWidth, body: document.body.scrollWidth - document.body.clientWidth, sideways: sideways, clipped: clipped, over: over.slice(0, 8) });
    })()
    """

    private struct Measured {
        let doc: Int
        let body: Int
        let sideways: [String]
        let clipped: [String]
        let over: [String]
    }

    private func read(_ webView: WKWebView, _ script: String) async throws -> Any? {
        try await webView.callAsyncJavaScript(script, arguments: [:], in: nil, contentWorld: .page)
    }

    private func measured(_ webView: WKWebView) async throws -> Measured {
        let value = try await read(webView, "return " + Self.layout)
        let json = try XCTUnwrap(value as? String)
        let parsed = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any])
        return Measured(
            doc: parsed["doc"] as? Int ?? -1,
            body: parsed["body"] as? Int ?? -1,
            sideways: parsed["sideways"] as? [String] ?? [],
            clipped: parsed["clipped"] as? [String] ?? [],
            over: parsed["over"] as? [String] ?? []
        )
    }

    /// Reading scale [scale], every `.result` line given a reply as the page writes one,
    /// entrance motion finished, and two frames for layout to land.
    private func settle(_ webView: WKWebView, scale: Double) async throws {
        _ = try await read(webView, """
        document.documentElement.style.setProperty('--control-ui-text-scale', '\(scale)');
        document.querySelectorAll('.result').forEach(function (r) { if (!r.textContent.trim()) { r.textContent = 'Connected. The gateway answered and this device is paired with it.'; } });
        await document.fonts.ready;
        for (const a of document.getAnimations()) { try { a.finish(); } catch (e) {} }
        await new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r)));
        return true;
        """)
    }

    /// The probe can see what it is looking for: a string that refuses to wrap and a box
    /// too short for its line both register, and are then taken away.
    private func assertProbeBites(_ webView: WKWebView, _ where_: String) async throws {
        _ = try await read(webView, """
        const w = document.createElement('div'); w.id = 'probe-wide'; w.style.whiteSpace = 'nowrap'; w.textContent = '\(Self.unbroken)\(Self.unbroken)'; document.body.appendChild(w);
        const c = document.createElement('div'); c.id = 'probe-clip'; c.style.cssText = 'height:8px;overflow:hidden;font-size:16px'; c.textContent = 'cut off'; document.body.appendChild(c);
        return true;
        """)
        let seen = try await measured(webView)
        XCTAssertTrue(seen.doc > 0 || seen.body > 0 || seen.over.contains { $0.contains("probe-wide") }, "\(where_): the probe did not see a string that refuses to wrap")
        XCTAssertTrue(seen.clipped.contains { $0.contains("probe-clip") }, "\(where_): the probe did not see a clipped line")
        _ = try await read(webView, "document.getElementById('probe-wide').remove(); document.getElementById('probe-clip').remove(); return true;")
    }

    /// A web view of [width] in a window, with [scripts], loaded with the bundled [page].
    private func load(_ page: URL, directory: URL, width: CGFloat, scripts: WKUserContentController, before: (WKWebView) -> Void) async -> (WKWebView, UIWindow) {
        let configuration = WKWebViewConfiguration()
        configuration.userContentController = scripts
        let frame = CGRect(x: 0, y: 0, width: width, height: 874)
        let webView = WKWebView(frame: frame, configuration: configuration)
        // The hosts answer the page through their web view, so it is theirs before the page asks.
        before(webView)
        let window = UIWindow(frame: frame)
        window.addSubview(webView)
        window.isHidden = false
        let waiter = SurfaceLayoutNavigationWaiter()
        webView.navigationDelegate = waiter
        webView.loadFileURL(page, allowingReadAccessTo: directory)
        await waiter.waitForLoad()
        return (webView, window)
    }

    private func until(_ what: String, _ webView: WKWebView, _ condition: String) async throws {
        let deadline = Date().addingTimeInterval(15)
        while Date() < deadline {
            if try await read(webView, "return " + condition) as? Bool == true { return }
            try await Task.sleep(for: .milliseconds(100))
        }
        XCTFail("timed out waiting for \(what)")
    }

    private func check(_ webView: WKWebView, _ where_: String, sideways: Bool, clipping: Bool) async throws {
        for scale in [1.0, 1.5] {
            try await settle(webView, scale: scale)
            let seen = try await measured(webView)
            let at = "\(where_) at \(scale)"
            if sideways {
                XCTAssertEqual(seen.doc, 0, "\(at): the document scrolls sideways; past the edge: \(seen.over)")
                XCTAssertEqual(seen.body, 0, "\(at): the body scrolls sideways; past the edge: \(seen.over)")
                XCTAssertEqual(seen.sideways, [], "\(at): a container of ours scrolls sideways")
            }
            if clipping {
                XCTAssertEqual(seen.clipped, [], "\(at): text clipped by its box")
            }
        }
    }

    private func settings(width: CGFloat, sideways: Bool, clipping: Bool) async throws {
        let page = try XCTUnwrap(SettingsSpec.page, "core/ui/settings.html is not in the bundle")
        let store = GatewayStore(defaults: defaults, key: "gateway", legacyKey: "legacy")
        XCTAssertNotNil(store.add(label: "Atlas-gateway-on-a-long-hostname-with-no-spaces", url: "https://home-host-with-a-long-machine-name.tailnet1234567.ts.net:18789/control"))
        let host = SettingsHost(
            store: store, connection: ConnectionState(), notices: NoticeBoard(),
            onClose: {}, onConnect: {}, onOpenAbout: {}, onOpenControlUiSettings: {}
        )
        let scripts = WKUserContentController()
        scripts.add(host, name: SettingsHost.messageName)
        scripts.addUserScript(WKUserScript(source: host.bootstrapScript(), injectionTime: .atDocumentStart, forMainFrameOnly: true))
        let (webView, window) = await load(page, directory: page.deletingLastPathComponent(), width: width, scripts: scripts) { host.webView = $0 }
        defer {
            webView.removeFromSuperview()
            window.isHidden = true
            scripts.removeScriptMessageHandler(forName: SettingsHost.messageName)
        }
        try await until("Settings to list the long gateway", webView, "document.body.innerText.indexOf('tailnet1234567') >= 0")
        try await assertProbeBites(webView, "Settings")
        let tabs = try await read(webView, "return JSON.stringify([].map.call(document.querySelectorAll('[role=tab]'), function (t) { return t.hidden ? '' : t.id; }).filter(Boolean));") as? String ?? "[]"
        let ids = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(tabs.utf8)) as? [String])
        XCTAssertFalse(ids.isEmpty, "Settings drew no tabs to measure")
        for tab in ids {
            try await until("the \(tab) panel", webView, "(function () { document.getElementById('\(tab)').click(); return document.getElementById('\(tab)').getAttribute('aria-selected') === 'true'; })()")
            try await check(webView, "Settings, \(tab), \(Int(width))px", sideways: sideways, clipping: clipping)
        }
    }

    private func about(width: CGFloat, sideways: Bool, clipping: Bool) async throws {
        let page = try XCTUnwrap(AboutSurface.page, "core/ui/about.html is not in the bundle")
        let directory = try XCTUnwrap(AboutSurface.directory)
        let host = AboutHost(notices: NoticeBoard(), onClose: {})
        let scripts = WKUserContentController()
        scripts.add(host, name: AboutHost.messageName)
        scripts.addUserScript(WKUserScript(source: host.bootstrapScript(), injectionTime: .atDocumentStart, forMainFrameOnly: true))
        // The host's own answer, with the worst case the desktop's prove-about-overflow.mjs
        // was written from merged over it.
        let worst = """
        (function () {
          var api = window.clawDesktop;
          if (!api || typeof api.about !== 'function') { return; }
          var about = api.about.bind(api);
          api.about = function () {
            return about().then(function (state) {
              state.build = '1.0.1-dev.291.810552323b (810552323b-dirty, built 2026-09-20 03:34Z)';
              state.updateStatus = 'Updates: dev channel, installed automatically; last checked just now, up to date';
              state.gateway = { product: 'Nucleo', version: '\(Self.unbroken)', commit: '9be44ce0d53dcf98897c0c7c6abef25c45308117', openclawVersion: '2026.12.20' };
              return state;
            });
          };
        })();
        """
        scripts.addUserScript(WKUserScript(source: worst, injectionTime: .atDocumentStart, forMainFrameOnly: true))
        let (webView, window) = await load(page, directory: directory, width: width, scripts: scripts) { host.webView = $0 }
        defer {
            webView.removeFromSuperview()
            window.isHidden = true
            scripts.removeScriptMessageHandler(forName: AboutHost.messageName)
        }
        try await until("About to draw the long gateway row", webView, "document.body.innerText.indexOf('2026.12.20') >= 0")
        try await assertProbeBites(webView, "About")
        try await check(webView, "About, \(Int(width))px", sideways: sideways, clipping: clipping)
    }

    // MARK: The ninth rule

    func testNoSurfaceScrollsSidewaysAtEitherReadingScale() async throws {
        for width: CGFloat in [402, 380] {
            try await settings(width: width, sideways: true, clipping: false)
            try await about(width: width, sideways: true, clipping: false)
        }
    }

    // MARK: The tenth rule

    func testNoBoxClipsTheTextItHoldsAtEitherReadingScale() async throws {
        for width: CGFloat in [402, 380] {
            try await settings(width: width, sideways: false, clipping: true)
            try await about(width: width, sideways: false, clipping: true)
        }
    }
}

private final class SurfaceLayoutNavigationWaiter: NSObject, WKNavigationDelegate {
    private var continuation: CheckedContinuation<Void, Never>?
    private var finished = false

    func waitForLoad() async {
        if finished { return }
        await withCheckedContinuation { continuation = $0 }
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) { complete() }
    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) { complete() }
    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) { complete() }

    private func complete() {
        finished = true
        continuation?.resume()
        continuation = nil
    }
}
