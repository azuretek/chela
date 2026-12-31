import SwiftUI
import WebKit

/// The Control UI, hosted in a `WKWebView`.
///
/// Deliberately thin: this phase loads a URL, relays the page's theme colour and
/// reports whether the load worked, which is the one condition this client can
/// observe on its own and therefore the one notice it raises by itself.
///
/// The navigation delegate the file used to say was absent for a reason is here
/// now for exactly that reason: it exists to answer "did the page load", and the
/// notice board is what consumes the answer. Phase 4's certificate pinning
/// attaches to the same two methods, so it joins a surface that already has a job
/// rather than inventing one.
struct WebView: UIViewRepresentable {
    /// The gateway to load. The address and the name travel together, because a
    /// failure has to name the gateway it was about.
    let gateway: Gateway

    /// Which appearance the app is in, so the page can be told.
    ///
    /// The relay is two-way: the page reports the colour it is actually painted
    /// with (see `themeScript`), and the app passes the appearance down in return.
    /// Down is the web view's own trait collection, which is what a page's
    /// `prefers-color-scheme` resolves against, so `system` keeps following the
    /// device live and an explicit light or dark pins the page to the same answer
    /// the native chrome is wearing. Nothing is written into the page: the hidden
    /// leg is the platform's own channel, and a page we do not own is not a place
    /// to inject state. See the note on `WebView.themeScript`.
    let appearance: AppearanceMode

    /// The page's own background, so the strips the safe area leaves above and
    /// below it are painted with the page's colour rather than the window's.
    ///
    /// Handed down from the view that owns it rather than read here, because
    /// the strips are outside this view: the web view cannot paint what it does
    /// not cover.
    @Binding var themeColour: Color

    /// How many times the page has reported its theme. Every report counts, a
    /// repeat of the same background included, because a theme change can move
    /// the accent and leave the background where it was: the colour alone did not
    /// change, so nothing re-read the theme and the app icon stayed on the old one
    /// (caught by ThemeIconUITests, 2026-09-25).
    @Binding var themeReports: Int

    /// Where a failed or recovered load is reported. Held rather than observed:
    /// this view raises, and the banner in ContentView draws.
    let notices: NoticeBoard

    /// What the settings page's gateway rows read for their badge.
    ///
    /// This view is the only thing that knows whether a load is in flight, so it
    /// is where the phase is set, and the settings host reads it rather than
    /// sniffing the web view for it.
    let connection: ConnectionState

    /// Whether the gateway is refusing this device until it is approved. Fed by
    /// the injected observer, which watches the page's own gateway socket: a
    /// pairing refusal closes that socket with the policy code, which is an event
    /// inside the page rather than a navigation failure, so it is the one
    /// connection state this view cannot learn from the navigation delegate. See
    /// `PairingBridge` and `Pairing`.
    let pairing: PairingState

    /// Raised when the App-settings affordance in the Control UI's footer is
    /// pressed. This view owns the gateway page the affordance is injected into,
    /// so it is where the bridge that answers it is registered; the ask is
    /// relayed up to the view that owns the settings sheet. See
    /// `AppSettingsAffordance` and `AppSettingsBridge`.
    let onOpenAppSettings: () -> Void

    /// The handle on this page, so a settings action can ask the Control UI to do
    /// something the Control UI owns: today, open its own settings. Filled in
    /// here because this view is what makes the web view; see `GatewayPage`.
    let pageControl: GatewayPage

    /// Whether prompts carry this client's context block: the Behaviour tab's
    /// switch, as `GatewayStore` holds it. Installed with the page, and pushed into
    /// the live page whenever it moves, because the hook reads it on every send.
    let promptMetadata: Bool

    /// The loading cover, held from the start of every load until the page has
    /// painted. This view is the only thing that sees a navigation start, so it is
    /// where the cover is raised; ContentView draws it. See PageCover.
    let cover: PageCover

    /// Remembers what has been asked for, so a SwiftUI update cannot reload the
    /// page under the user. `updateUIView` runs on every layout pass, and the
    /// web view's own `url` is not a usable guard for that: it stays nil until
    /// the navigation commits, so the pass that follows `load` would load it a
    /// second time.
    ///
    /// It is also where the page's theme colour arrives: the script this view
    /// injects posts it through a message handler, which is the only route from
    /// the page back into this app until Phase 4's certificate pinning gives
    /// the navigation delegate a reason to exist.
    final class Coordinator: NSObject, WKScriptMessageHandler, WKNavigationDelegate {
        /// The last app frame inset handed to the page, so the push from
        /// `updateUIView` is one call per actual move rather than one per
        /// layout pass. The web view covers the whole screen and the inset is the
        /// safe area, so a rotation is the only thing that moves it.
        var appliedFrameInset: String?
        var requested: URL?
        var recoveryGatewayId: String?
        var rendererRecoveryUsed = false
        var rendererRecoveryPending = false
        var rendererRecoveryCancelled = false
        weak var recoveryWebView: WKWebView?
        weak var pageControl: GatewayPage?
        /// The last appearance pushed down to this web view, so `updateUIView`
        /// only touches the view and the page when it actually changed.
        var appliedAppearance: AppearanceMode?
        /// The last pairing retry beat this view acted on, so a bump of the
        /// state's `retryTick` reloads the page exactly once. Auto-recovery drives
        /// this: while the pairing screen is up the state ticks on a cadence, and
        /// each new tick reloads the page to make a fresh connect attempt that
        /// picks up an approval without a relaunch.
        var appliedRetryTick: Int = 0
        /// The App-settings affordance's host bridge, held here so the content
        /// controller's strong reference to it does not outlive this coordinator.
        /// It answers the one message the injected footer control posts.
        let appSettings: AppSettingsBridge
        /// Where the page's selection report lands (`SelectionMenu`), held here so
        /// the content controller's strong reference does not outlive this coordinator.
        let selectionMenu = SelectionMenuBridge()
        /// The web view's content controller, held so the token handoff script can
        /// be replaced before each load. The token is read fresh every connect, so
        /// a rotated one self-heals; holding the controller rather than the token
        /// is what keeps a credential out of this object between loads.
        weak var contentController: WKUserContentController?
        /// The token handoff user script currently installed, so it can be removed
        /// before the next one is added rather than stacking a script per load.
        var nativeAuthScript: WKUserScript?
        /// The device-identity seed script currently installed, so it can be
        /// removed before the next one is added rather than stacking a script per
        /// load. Reinstalled on every load like the token handoff, because the
        /// persisted identity is read fresh from the Keychain each connect, so a
        /// value captured on a previous run is seeded into the page before it
        /// boots and the gateway recognises the already-paired device.
        var deviceIdentitySeedScript: WKUserScript?
        /// The Behaviour switch as the page was last handed it, so `updateUIView`
        /// pushes it once per move rather than once per layout pass.
        var appliedPromptMetadata: Bool?
        /// The document-start configuration for the switch as it now stands, so a
        /// later load of this page carries it too; replaced, never stacked.
        var promptMetadataScript: WKUserScript?
        /// The pairing observer's host bridge, held here so the content
        /// controller's strong reference to it does not outlive this coordinator.
        /// It reads the observer's reports and drives the pairing state.
        let pairingBridge: PairingBridge
        private let themeColour: Binding<Color>
        private let themeReports: Binding<Int>
        private let notices: NoticeBoard
        private let connection: ConnectionState
        /// The gateway's name, for the notice a failed load raises. Carried
        /// rather than read from `Gateway`, which no longer has a default to
        /// read, and rather than re-derived from a URL that a provisional
        /// failure may not have delivered yet.
        private let gatewayName: String
        /// The same gateway's id, for the row that reports the phase. A name can
        /// be edited; the id cannot, and a row is looked up by id.
        private let gatewayId: String

        /// The pairing state the observer's bridge drives, held so the navigation
        /// legs can report `connecting` before a load and `failed` when a load
        /// itself fails, keeping those apart from the pairing state the socket
        /// close carries.
        private let pairing: PairingState

        /// The loading cover the navigation legs raise and release.
        private let cover: PageCover

        init(
            themeColour: Binding<Color>,
            themeReports: Binding<Int>,
            notices: NoticeBoard,
            connection: ConnectionState,
            pairing: PairingState,
            gatewayName: String,
            gatewayId: String,
            cover: PageCover,
            onOpenAppSettings: @escaping () -> Void
        ) {
            self.cover = cover
            self.themeColour = themeColour
            self.themeReports = themeReports
            self.notices = notices
            self.connection = connection
            self.pairing = pairing
            self.gatewayName = gatewayName
            self.gatewayId = gatewayId
            self.appSettings = AppSettingsBridge(onOpen: onOpenAppSettings)
            self.pairingBridge = PairingBridge(state: pairing) { [cover] report in
                // Connect pressed on the Control UI's own login gate: the loading
                // screen at once, lifted once the interface has rendered, or its
                // failed state with Try again. See PageCover.connectPressed.
                switch report {
                case .pressed: cover.connectPressed()
                case .rendered: cover.connectRendered()
                case .failed(let title): cover.connectFailed(title)
                case .gateShown(let title): cover.gateShown(title: title)
                case .gateGone: cover.gateGone()
                case .pageReady: cover.pageReady()
                case .pairing: cover.connectAnsweredByPairing()
                }
            }
        }

        func userContentController(
            _ controller: WKUserContentController,
            didReceive message: WKScriptMessage
        ) {
            guard message.name == WebView.themeMessageName,
                  let parts = message.body as? [NSNumber],
                  parts.count == 3
            else { return }
            themeReports.wrappedValue &+= 1
            themeColour.wrappedValue = Color(uiColor: UIColor(
                red: CGFloat(parts[0].doubleValue) / 255,
                green: CGFloat(parts[1].doubleValue) / 255,
                blue: CGFloat(parts[2].doubleValue) / 255,
                alpha: 1
            ))
        }

        /// The page loaded. Whatever a previous failure said about this gateway is
        /// no longer true, so the notice the banner is showing comes down.
        /// Initial load, explicit retry and pairing navigation cover the page
        /// until it paints. Ordinary background/foreground does not navigate.
        func webView(_ webView: WKWebView, didStartProvisionalNavigation navigation: WKNavigation!) {
            Task { @MainActor in cover.hold() }
        }

        /// The response arrived and the page began to load: the cover's progress
        /// bar reaches the shared curve's `navigated` milestone, as the desktop's does.
        func webView(_ webView: WKWebView, didCommit navigation: WKNavigation!) {
            Task { @MainActor in cover.reached("navigated") }
        }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            Task { @MainActor in
                cover.reached("dom")
                // The cover waits for the page to PAINT, because a finished load is
                // not a page on screen. See PageCover and core/render-ready.js.
                if let probe = RenderReady.probe {
                    cover.loaded { [weak webView] in
                        guard let webView else { return }
                        _ = try await webView.callAsyncJavaScript("return await (" + probe + ");", contentWorld: .page)
                    }
                } else {
                    cover.lift("no-probe")
                }
                notices.connectionRecovered()
                connection.connected(gatewayId)
                // The page's HTML loaded, which is NOT the same as the gateway
                // socket opening: a device the gateway has not approved still
                // gets the page, then has its socket closed for pairing. So this
                // leg does not move the pairing state to authenticated; the
                // observer does that on the socket's `open`. All this does is
                // leave the pairing state as it was, so a reload that succeeds
                // (the auto-recovery retry) does not itself clear a pairing screen
                // before the socket has actually opened.
            }
        }

        /// The page could not be fetched at all.
        ///
        /// A provisional failure is the one that means the host never answered, or
        /// answered with something that is not a page, which is the condition the
        /// desktop reports as "Cannot connect". A cancelled request is not a
        /// failure of the gateway and is ignored: it is what a superseded load
        /// reports, and raising a banner for it would announce a problem every
        /// time a navigation was replaced.
        func webView(
            _ webView: WKWebView,
            didFailProvisionalNavigation navigation: WKNavigation!,
            withError error: Error
        ) {
            report(error)
        }

        /// A load that got as far as a response and then failed, or a page that
        /// died after it was up. Both mean the Control UI is not on screen, which
        /// is the same sentence to the reader.
        func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
            report(error)
        }

        func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
            // The desktop's rendererGone: the page's process died under it.
            IssueReporter.shared.report("rendererGone")
            let lostRequest = requested
            Task { @MainActor in
                guard !rendererRecoveryCancelled, pageControl?.webView === webView,
                      recoveryGatewayId == gatewayId, requested == lostRequest else { return }
                if pairing.phase == .authenticated && !rendererRecoveryUsed {
                    rendererRecoveryPending = true
                }
                notices.connectionFailed(
                    label: gatewayName,
                    description: "The page stopped responding. Try connecting again."
                )
                connection.failed(gatewayId)
                cover.lift("page-terminated")
                resumeTerminatedRenderer()
            }
        }

        @MainActor
        func resumeTerminatedRenderer() {
            guard rendererRecoveryPending, !rendererRecoveryUsed, !rendererRecoveryCancelled,
                  UIApplication.shared.applicationState == .active,
                  recoveryGatewayId == gatewayId,
                  let webView = recoveryWebView, pageControl?.webView === webView,
                  pairing.phase == .authenticated else { return }
            rendererRecoveryPending = false
            rendererRecoveryUsed = true
            connection.connecting(gatewayId)
            pairing.connecting()
            if let controller = contentController {
                WebView.installNativeAuth(controller, gatewayId: gatewayId, previous: &nativeAuthScript)
                WebView.installDeviceIdentitySeed(controller, previous: &deviceIdentitySeedScript)
            }
            // Only committed page-owned storage survives this new document.
            webView.reload()
        }

        private func report(_ error: Error) {
            let urlError = error as? URLError
            if urlError?.code == .cancelled { return }
            let description = urlError?.localizedDescription ?? error.localizedDescription
            Task { @MainActor in
                // The cover stays, in the shared loading page's failed state with
                // Try again, rather than coming down onto a page that did not load
                // (2026-09-25). The notice still says why.
                cover.fail("load-failed")
                notices.connectionFailed(label: gatewayName, description: description)
                connection.failed(gatewayId)
                // A load that never reached a page is a network/host failure, not
                // pairing: the gateway did not get far enough to refuse the
                // device. Kept distinct so the pairing screen does not show for a
                // dropped connection.
                pairing.failed()
            }
        }
    }

    /// The name the injected script posts under.
    static let themeMessageName = "clawTheme"

    /// The hook the app calls to make the page report again.
    ///
    /// The script installs it, and the app calls it whenever the appearance
    /// changes, so the strips are repainted at the moment of the choice rather
    /// than at the next trait propagation. Named with the same prefix as the
    /// message, because both are one relay's two ends.
    static let themeReportHook = "__clawThemeReport"

    /// Reports the page's own background as three channel values, and re-reports
    /// whenever the page's theme changes.
    ///
    /// Two things about this are deliberate, and both were arrived at by getting
    /// them wrong first.
    ///
    /// **It reads the page's background, not its `theme-color` meta.** The meta is
    /// declared per `prefers-color-scheme`, which is the *device's* appearance, and
    /// the Control UI's own theme picker is free to disagree with it: set the
    /// Control UI to light on a phone in dark mode and the page is cream while the
    /// media query still says dark. Reading the meta then reports a colour the page
    /// is not painted with, and the strips come out black on a light page. Assigning
    /// `var(--bg)` to a real property and reading the *computed* value makes the
    /// engine answer for the page as it is actually styled, whatever the palette was
    /// authored in, which is also how the desktop's relay reads the same page (see
    /// readTheme in desktop/src/preload.cjs). The meta stays as the fallback for a
    /// page that paints itself some other way.
    ///
    /// **It watches for changes rather than reading once.** The theme picker
    /// rewrites `data-theme` and `data-theme-mode` in place with no navigation, so
    /// there is no load event to hang this off; the attribute IS the event. The same
    /// observer catches the page repainting after a `prefers-color-scheme` change,
    /// which is the leg the app drives when the appearance is changed here.
    ///
    /// **And an imported CUSTOM theme is not an attribute at all**, which is the
    /// leg this missed. Upstream keeps such a theme in a style tag in the head
    /// and rewrites that tag text for the next import, so the theme attribute
    /// stays custom and the observer above receives nothing: the strips and the
    /// token re-read kept the previous theme after a second import. Reported
    /// 2026-09-25, and measured by CustomThemeFollowTests.
    ///
    /// `WKWebView.themeColor` is the native route to the same value and was tried
    /// first, on the reasoning that a property beats an injected script. Observed
    /// through KVO it never delivered a value, and left the strips the window's
    /// colour while looking like it worked. A mechanism that silently does nothing
    /// is worse here than no mechanism, so it was replaced rather than kept
    /// alongside this.
    /// Not private, deliberately: the tests drive THIS script against a page, so
    /// what they exercise is the relay that ships rather than a copy of it.
    static var themeScript: String {
        """
        (function () {
        \(ThemeTokens.srgbHelper)
          // A colour as three channels, or null. Anything not fully opaque is a
          // failure rather than a colour: `rgba(0, 0, 0, 0)` is what a probe
          // resolves to when the token does not exist at all, and reading it as
          // black would paint the strips black on precisely the pages that have
          // no background of their own.
          function channels(colour) {
            if (typeof colour !== 'string') { return null; }
            var text = colour.trim().toLowerCase();
            var hex = /^#([0-9a-f]{3}|[0-9a-f]{6})$/.exec(text);
            if (hex) {
              var digits = hex[1];
              if (digits.length === 3) {
                digits = digits[0] + digits[0] + digits[1] + digits[1] + digits[2] + digits[2];
              }
              return [parseInt(digits.slice(0, 2), 16), parseInt(digits.slice(2, 4), 16), parseInt(digits.slice(4, 6), 16)];
            }
            var rgb = /^rgba?\\(\\s*([\\d.]+)[\\s,]+([\\d.]+)[\\s,]+([\\d.]+)\\s*(?:[,/]\\s*([\\d.]+%?)\\s*)?\\)$/.exec(text);
            if (!rgb) { return null; }
            if (rgb[4] !== undefined) {
              var alpha = rgb[4].indexOf('%') >= 0 ? parseFloat(rgb[4]) / 100 : parseFloat(rgb[4]);
              if (!(alpha > 0.5)) { return null; }
            }
            // Held to 0-255 so a page cannot hand the app a colour channel out of
            // range, the same way the desktop parses every value before it reaches
            // an API.
            var out = [];
            for (var i = 1; i <= 3; i += 1) {
              var n = Math.round(Number(rgb[i]));
              if (!isFinite(n)) { return null; }
              out.push(Math.min(255, Math.max(0, n)));
            }
            return out;
          }

          // The page's background, through a real property so the engine
          // flattens whatever notation the palette was authored in. The probe is
          // temporary and changes nothing about the page.
          function pageBackground() {
            var probe = document.createElement('span');
            probe.setAttribute('aria-hidden', 'true');
            probe.style.cssText = 'position:fixed;top:-9999px;left:-9999px;height:0;pointer-events:none;background-color:var(--bg)';
            document.documentElement.appendChild(probe);
            var value = getComputedStyle(probe).backgroundColor;
            probe.remove();
            return value;
          }

          // What the page declares for the appearance in force. Only reached when
          // the page paints its background some way the probe cannot see.
          function declaredColour() {
            var dark = window.matchMedia('(prefers-color-scheme: dark)').matches;
            var meta = document.querySelector('meta[name="theme-color"][media*="' + (dark ? 'dark' : 'light') + '"]')
                    || document.querySelector('meta[name="theme-color"]');
            return meta ? (meta.getAttribute('content') || '') : '';
          }

          function report() {
            var rgb = channels(clawSrgb(pageBackground())) || channels(declaredColour());
            if (!rgb) { return; }
            try { window.webkit.messageHandlers.\(themeMessageName).postMessage(rgb); } catch (e) {}
          }

          // The app calls this when the appearance changes, which is the one case
          // the observer cannot see: the trait collection moved before the page
          // re-resolved its own palette.
          window.\(themeReportHook) = report;

          report();
          try { window.matchMedia('(prefers-color-scheme: dark)').addEventListener('change', report); } catch (e) {}
          try {
            new MutationObserver(report).observe(document.documentElement, {
              attributes: true,
              attributeFilter: ['data-theme', 'data-theme-mode', 'data-theme-resolved', 'style', 'class']
            });
          } catch (e) {}
          // A CUSTOM theme is not an attribute at all, which is the leg above
          // cannot see: upstream keeps an imported theme in a STYLE TAG in the
          // document head and REWRITES that tag text for the next import, so every
          // root attribute stays put. The head is watched as well, and only for its
          // STYLE elements: a style tag added, removed or retyped is a palette
          // change, where the built-in palettes arrive as LINK elements
          // (syncThemePaletteStylesheet) and cannot wake this.
          function touchesAStyleTag(records) {
            for (var i = 0; i < records.length; i += 1) {
              var record = records[i];
              if (record.target && record.target.nodeName === 'STYLE') { return true; }
              var added = record.addedNodes || [];
              for (var a = 0; a < added.length; a += 1) {
                if (added[a] && added[a].nodeName === 'STYLE') { return true; }
              }
              var removed = record.removedNodes || [];
              for (var r = 0; r < removed.length; r += 1) {
                if (removed[r] && removed[r].nodeName === 'STYLE') { return true; }
              }
            }
            return false;
          }
          try {
            new MutationObserver(function (records) {
              if (touchesAStyleTag(records)) { report(); }
            }).observe(document.head, { childList: true, subtree: true, characterData: true });
          } catch (e) {}
        })();
        """
    }

    /// The standalone sizing and pinning the Control UI applies for itself, applied
    /// here because a `WKWebView` cannot report the mode that would apply it.
    ///
    /// The page declares `viewport-fit=cover` and, inside its own
    /// `@media (display-mode: standalone)` block, sizes `html, body` to `100dvh`
    /// and pins `body` with `position: fixed; inset: 0`. A home-screen web app
    /// reports `standalone` and gets that; a `WKWebView` reports `browser` and does
    /// not, so with the web view covering the whole screen (see
    /// `ContentView.controlUiPage`) the page's `100dvh` surfaces, its navigation
    /// drawer among them, would stop short of the screen edge. This sets that part
    /// of the rule and nothing else.
    ///
    /// It does NOT pad `body` by `--safe-area-*`, and must not start. The page
    /// insets its own content once, on `openclaw-app`, whose `padding` reads the
    /// same `--safe-area-*` tokens (upstream #160388, "one safe-area owner for
    /// every in-flow route"). A body padding here adds a second copy of the same
    /// inset, which put the Control UI's header a whole status bar lower than it
    /// belongs on a phone (reported 2026-10-18: about 123pt of empty band on an
    /// iPhone whose inset is 62pt, the inset counted twice). Whatever the page does
    /// with the tokens, this client never adds its own.
    ///
    /// It names no class of the Control UI's: it touches `html` and `body` only,
    /// so it couples to nothing the page draws.
    ///
    /// At document START and as a `<style>` appended to `documentElement`, so it is
    /// present before the page's first paint and does not wait on `<head>`, which
    /// may not exist yet at document start.
    ///
    /// Not private: `WebViewSafeAreaTests` reads it through `@testable import` to
    /// assert the rule and to install the exact bytes the app installs.
    static var safeAreaCss: String {
        "html,body{height:100dvh}"
        + "body{position:fixed;inset:0}"
    }

    static var safeAreaScript: String {
        // The CSS has no single quote, so a single-quoted JS literal carries it verbatim.
        """
        (function () {
          var css = '\(Self.safeAreaCss)';
          var style = document.createElement('style');
          style.setAttribute('data-claw-safe-area', '');
          style.textContent = css;
          (document.head || document.documentElement).appendChild(style);
        })();
        """
    }

    /// The region this app's own chrome leaves for the page: the status-bar band
    /// and the home indicator, which the web view covers so that the Control UI
    /// 100dvh surfaces can fill the screen, and which are nonetheless ours.
    ///
    /// Read from the window rather than handed down, because this view is the
    /// thing that knows its own window. At `makeUIView` time the view may
    /// not be in one yet, which is why the installation is not the only word on
    /// it: the push from `updateUIView` runs once the view is on screen
    /// and settles the value, so a first pass that knew nothing is corrected
    /// rather than silent.
    static func windowSafeAreaInsets(for view: UIView?) -> UIEdgeInsets {
        if let window = view?.window { return window.safeAreaInsets }
        let scene = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first
        return scene?.windows.first { $0.isKeyWindow }?.safeAreaInsets ?? .zero
    }

    func makeCoordinator() -> Coordinator {
        Coordinator(
            themeColour: $themeColour,
            themeReports: $themeReports,
            notices: notices,
            connection: connection,
            pairing: pairing,
            gatewayName: gateway.label,
            gatewayId: gateway.id,
            cover: cover,
            onOpenAppSettings: onOpenAppSettings
        )
    }

    func makeUIView(context: Context) -> WKWebView {
        let configuration = WKWebViewConfiguration()
        // The Control UI plays audio and video in the page. Without this, iOS
        // hands playback to the system player, full screen and outside the page
        // it belongs to.
        configuration.allowsInlineMediaPlayback = true
        // The theme-colour relay, described above. Injected at document end so
        // the page's `theme-color` meta is in the document when it runs.
        let scripts = WKUserContentController()
        scripts.add(context.coordinator, name: Self.themeMessageName)
        scripts.addUserScript(WKUserScript(
            source: Self.themeScript,
            injectionTime: .atDocumentEnd,
            forMainFrameOnly: true
        ))
        // The standalone body inset, so the page insets its content while its
        // 100dvh surfaces (its slide-open navigation drawer among them) fill the
        // whole screen. At document START, so it is in force before the first
        // paint rather than reflowing after it. See safeAreaScript.
        scripts.addUserScript(WKUserScript(
            source: Self.safeAreaScript,
            injectionTime: .atDocumentStart,
            forMainFrameOnly: true
        ))
        // The app frame inset, and the half the body padding above cannot do.
        // That padding insets the page's CONTENT, which is all a padding can do: a
        // fixed-position overlay is not bounded by its ancestor's padding, so the
        // Control UI's Ask Open Claw surface anchors to the display edges and takes
        // its height from the window's inner height, which puts it across the
        // status bar and the home indicator. This publishes the region our chrome
        // leaves, and the shared script clamps the page's viewport-anchored
        // overlays to it. At document START, like the others, because the page
        // computes that geometry as it renders. See AppFrameInset.
        let frameInsets = Self.windowSafeAreaInsets(for: nil)
        scripts.addUserScript(WKUserScript(
            source: AppFrameInset.installation(top: Double(frameInsets.top), bottom: Double(frameInsets.bottom)),
            injectionTime: .atDocumentStart,
            forMainFrameOnly: true
        ))
        // The client-context hook, and the same bytes the desktop installs: the
        // script is read from core/spec/prompt-metadata.json rather than ported,
        // so the two clients cannot drift into two dialects.
        //
        // At document START, unlike the theme relay above, because it replaces
        // `WebSocket.prototype.send` before the page opens a socket. Installed
        // at the end of the document it would be racing a socket the page had
        // already opened, and the frames it missed would be silent.
        // This client's identity, the same bytes the desktop and Android install,
        // read from core/spec/client-identity.json. At document start because the
        // Control UI reads it as its own script runs, to name Núcleo first.
        scripts.addUserScript(WKUserScript(
            source: ClientIdentity.installation(),
            injectionTime: .atDocumentStart,
            forMainFrameOnly: true
        ))
        scripts.addUserScript(WKUserScript(
            source: PromptMetadata.installation(enabled: promptMetadata),
            injectionTime: .atDocumentStart,
            forMainFrameOnly: true
        ))
        context.coordinator.appliedPromptMetadata = promptMetadata
        // The App-settings affordance, the same bytes the desktop installs, read
        // from core/spec/app-settings-affordance.json rather than ported. Its
        // host bridge posts to the handler registered above; open() is wired onto
        // the same global the config sits on. At document START so the bridge is
        // in place before the footer renders, and the script's own DOMContentLoaded
        // guard is what waits for the footer rather than a fixed delay.
        scripts.add(context.coordinator.appSettings, name: AppSettingsBridge.messageName)
        scripts.addUserScript(WKUserScript(
            source: AppSettingsAffordance.installation(),
            injectionTime: .atDocumentStart,
            forMainFrameOnly: true
        ))
        // The selection report (`SelectionMenu`), the same bytes Android installs, read
        // from core/spec/selection-menu.json: it tells `GatewayWebView` when the page's
        // own selection toolbar is up over a passage that is not editable, so iOS's edit
        // menu is not drawn over it. At document START so it is listening before the
        // page draws its first toolbar.
        if !SelectionMenu.script.isEmpty {
            scripts.add(context.coordinator.selectionMenu, name: SelectionMenu.messageName)
            scripts.addUserScript(WKUserScript(
                source: SelectionMenu.script,
                injectionTime: .atDocumentStart,
                forMainFrameOnly: true
            ))
        }
        // The device-identity capture, and the same bytes the desktop's owner
        // holds: the script is read from core/spec/device-identity.json rather
        // than ported, so there is one copy of it. It reads the page's device
        // keypair from localStorage and posts it to the handler registered here
        // whenever it changes, and `DeviceIdentityBridge` writes it to the
        // Keychain, which survives an app uninstall. The seed script that
        // restores it is (re)installed per load in `installNativeAuth`'s
        // neighbour below, at document start, before the page reads the storage
        // key. At document START, before the page constructs its own storage
        // reads, for the same reason the other hooks are.
        let deviceIdentityBridge = DeviceIdentityBridge()
        scripts.add(deviceIdentityBridge, name: DeviceIdentityBridge.messageName)
        scripts.addUserScript(WKUserScript(
            source: DeviceIdentity.captureScript,
            injectionTime: .atDocumentStart,
            forMainFrameOnly: true
        ))
        // The device-pairing observer, and the same bytes a later Android client
        // would run: the script is read from core/spec/pairing.json rather than
        // ported, so there is one copy of it. It wraps the page's `WebSocket` and
        // posts to the handler registered here when the gateway socket opens or
        // closes for a pairing reason, which is the one connection state the
        // navigation delegate cannot see: the page's HTML loaded, so the socket
        // close is an event inside the page. At document START, before the page
        // constructs its socket, for the same reason the client-context hook is;
        // installed later it would wrap a socket the page had already opened.
        scripts.add(context.coordinator.pairingBridge, name: PairingBridge.messageName)
        scripts.addUserScript(WKUserScript(
            source: Pairing.observerScript,
            injectionTime: .atDocumentStart,
            forMainFrameOnly: true
        ))
        // The login gate's Connect watcher, the same bytes the desktop installs,
        // read from core/spec/login-gate-connect.json. It posts on the pairing
        // observer's channel registered just above, so the Control UI's own
        // Connect press raises the loading screen. At document START so its
        // capture listeners are in place before the gate can be drawn.
        if let connectScript = LoginGateConnect.script {
            scripts.addUserScript(WKUserScript(
                source: connectScript,
                injectionTime: .atDocumentStart,
                forMainFrameOnly: true
            ))
        }
        // The reconnect-resume shim, read from core/spec/reconnect-resume-shim.json
        // rather than ported, for the same reason the observer above is. It wraps
        // the page's `WebSocket.send` and drops the Control UI's reserved
        // reconnect-resume marker from a chat.send frame before it leaves the
        // page: the gateway strips that marker only for a client it counts as an
        // operator UI, and this client connects with its native descriptor, so
        // the send is refused as an invalid param and the page's next attempt
        // carries the marker again. At document START, before the page's own
        // script can capture or call send, for the same reason the client-context
        // hook above is; installed later it would be racing a socket the page had
        // already opened.
        //
        // A SHIM, and it says so: it goes when a released gateway strips the
        // reserved field for every client, whatever the connect descriptor says,
        // which is the trigger the spec's own why list names. Only this client
        // needs it, because the gateway's strip already covers a browser Control
        // UI connection.
        scripts.addUserScript(WKUserScript(
            source: ReconnectResumeShim.script,
            injectionTime: .atDocumentStart,
            forMainFrameOnly: true
        ))
        // The outbox reconcile, the same bytes the desktop installs, read from
        // core/spec/outbox-reconcile.json rather than ported. It watches the
        // page's queued messages and settles one the Control UI leaves stuck on a
        // live connection against the gateway's record: delivered, or sent once
        // under its own send id. At document START because it wraps the page's
        // WebSocket constructor, which has to precede the page's own socket. A
        // stand-in with a named removal trigger in the spec's why list.
        scripts.addUserScript(WKUserScript(
            source: OutboxReconcile.script,
            injectionTime: .atDocumentStart,
            forMainFrameOnly: true
        ))
        // Native push, which the web view cannot do itself: the hooks the Control
        // UI calls to register this phone's push and to open a tapped
        // notification's item, answered by `PushBridge`. At document START,
        // before the page reads `window.openclawShell` as it boots.
        let pushBridge = PushBridge()
        scripts.addScriptMessageHandler(pushBridge, contentWorld: .page, name: PushBridge.messageName)
        scripts.addUserScript(WKUserScript(
            source: PushBridge.script,
            injectionTime: .atDocumentStart,
            forMainFrameOnly: true
        ))
        // Per-session attention (issue 212): the page's own presence report, read
        // off its socket by the shared observer, clears a viewed session's
        // delivered notifications. At document START, before the page opens its socket.
        if !AttentionBridge.script.isEmpty {
            scripts.add(AttentionBridge(), contentWorld: .page, name: AttentionBridge.messageName)
            scripts.addUserScript(WKUserScript(
                source: AttentionBridge.script,
                injectionTime: .atDocumentStart,
                forMainFrameOnly: true,
                in: .page
            ))
        }
        // What the Gateway withdrew while a push to remove it was dropped
        // (`Withdrawals`): the shared script asks on the page's own socket and posts
        // each answer to `WithdrawalsBridge`. At document START, before the page
        // opens its socket, because it wraps WebSocket.prototype.send.
        if !WithdrawalsBridge.script.isEmpty {
            scripts.add(WithdrawalsBridge.shared, contentWorld: .page, name: WithdrawalsBridge.messageName)
            scripts.addUserScript(WKUserScript(
                source: WithdrawalsBridge.script,
                injectionTime: .atDocumentStart,
                forMainFrameOnly: true,
                in: .page
            ))
        }
        // Whether this build is older than the gateway supports (`ClientSupport`): the
        // shared script hears the Control UI publish the gateway's identity and posts
        // the gateway's entry for this app to `ClientSupportBridge`. At document START,
        // so it is listening before the first publish.
        if !ClientSupportBridge.script.isEmpty {
            scripts.add(ClientSupportBridge.shared, contentWorld: .page, name: ClientSupportBridge.messageName)
            scripts.addUserScript(WKUserScript(
                source: ClientSupportBridge.script,
                injectionTime: .atDocumentStart,
                forMainFrameOnly: true,
                in: .page
            ))
        }
        // The gateway token, handed to the Control UI the way the page itself
        // expects it: `window.__OPENCLAW_NATIVE_CONTROL_AUTH__`, set at document
        // START, before the page reads it during boot and before it opens its
        // socket. Without this the page authenticates as nobody and the gateway
        // logs `auth=none reason=token_missing`. See `NativeControlAuth`, and
        // `installNativeAuth` below for why it is (re)installed here rather than
        // added once: the token is read fresh on every connect, so a rotated one
        // self-heals and none is ever held in this object.
        //
        // The content controller is kept on the coordinator so the token script
        // can be replaced before each load without rebuilding the web view.
        context.coordinator.contentController = scripts
        Self.installNativeAuth(
            scripts,
            gatewayId: gateway.id,
            previous: &context.coordinator.nativeAuthScript
        )
        Self.installDeviceIdentitySeed(
            scripts,
            previous: &context.coordinator.deviceIdentitySeedScript
        )
        configuration.userContentController = scripts
        // WebKit's default user agent stops at `Mobile/15E148`, which says
        // nothing about which client asked for the page. Naming ourselves is
        // what lets a gateway's own logs tell this app from Safari on the same
        // phone, and the Control UI only ever reads the user agent to detect a
        // legacy browser, so replacing the token is safe as well as useful.
        configuration.applicationNameForUserAgent = "\(Naming.mobileToken)/\(Naming.buildVersion)"

        let webView = GatewayWebView(frame: .zero, configuration: configuration)
        context.coordinator.selectionMenu.webView = webView
        // Not opaque, and painted with the system background rather than left
        // transparent: a transparent web view shows the window behind it for the
        // frame before the page paints, which reads as a flash of the wrong
        // colour in whichever appearance the user is not in.
        webView.isOpaque = false
        webView.backgroundColor = .systemBackground
        webView.scrollView.backgroundColor = .systemBackground
        // No scroll edge effect under the status bar. The web view runs edge to
        // edge, so iOS fades the top of its scroll view into the bar, and in the
        // dark palette that fade read as a strip darker than the page: measured on
        // the simulator, #101319 at the top of the band against a `--bg` of
        // #1d2230, sheet or no sheet (#127). The band is the page's `--bg`, so
        // nothing is drawn over it.
        webView.scrollView.topEdgeEffect.isHidden = true

        // The appearance the app is in, applied where the page can see it. A
        // WKWebView resolves a page's `prefers-color-scheme` from its own trait
        // collection, so this is the whole of the downward leg: no attribute is
        // written into a page we do not own, and an explicit light or dark here
        // is the same answer the native chrome and the settings surface are
        // wearing. `system` is `.unspecified`, which leaves the trait collection
        // driven by the device, so a live device change still reaches the page.
        webView.overrideUserInterfaceStyle = appearance.userInterfaceStyle

        // `allowsBackForwardNavigationGestures` is deliberately not set. The
        // Control UI is a single-page app, so there is no history worth
        // swiping through, and a swipe that moved the whole app off the page
        // with no visible back button would strand someone in it.
        webView.navigationDelegate = context.coordinator
        // Published before the first load, so the handle is there the moment a
        // settings sheet can ask for it. Weak on the other side, so this is not a
        // reference the page outlives.
        pageControl.webView = webView
        pushBridge.webView = webView
        WithdrawalsBridge.shared.webView = webView
        ClientSupportBridge.shared.webView = webView
        AttentionPath.shared.bridge = pushBridge
        context.coordinator.recoveryWebView = webView
        context.coordinator.pageControl = pageControl
        pageControl.resumeTerminatedRenderer = { [weak coordinator = context.coordinator] in
            coordinator?.resumeTerminatedRenderer()
        }
        return webView
    }

    static func dismantleUIView(_ webView: WKWebView, coordinator: Coordinator) {
        coordinator.rendererRecoveryCancelled = true
        coordinator.rendererRecoveryPending = false
        // A user content controller keeps its message handlers strongly, so
        // without this the coordinator outlives the view it was made for.
        webView.configuration.userContentController
            .removeScriptMessageHandler(forName: themeMessageName)
        webView.configuration.userContentController
            .removeScriptMessageHandler(forName: AppSettingsBridge.messageName)
        if !SelectionMenu.messageName.isEmpty {
            webView.configuration.userContentController
                .removeScriptMessageHandler(forName: SelectionMenu.messageName)
        }
        webView.configuration.userContentController
            .removeScriptMessageHandler(forName: PairingBridge.messageName)
        webView.configuration.userContentController
            .removeScriptMessageHandler(forName: DeviceIdentityBridge.messageName)
        webView.configuration.userContentController
            .removeScriptMessageHandler(forName: PushBridge.messageName, contentWorld: .page)
        webView.configuration.userContentController
            .removeScriptMessageHandler(forName: AttentionBridge.messageName, contentWorld: .page)
        webView.configuration.userContentController
            .removeScriptMessageHandler(forName: WithdrawalsBridge.messageName, contentWorld: .page)
        if !ClientSupportBridge.messageName.isEmpty {
            webView.configuration.userContentController
                .removeScriptMessageHandler(forName: ClientSupportBridge.messageName, contentWorld: .page)
        }
    }

    func updateUIView(_ webView: WKWebView, context: Context) {
        context.coordinator.recoveryGatewayId = gateway.id
        if context.coordinator.requested != gateway.url {
            context.coordinator.rendererRecoveryPending = false
            // A prompt is about the gateway that raised it: another gateway says its own.
            ClientSupportBridge.shared.forget(unless: PushStatus.origin(of: gateway.url))
        }
        // Before the load guard below, because the appearance has to reach a page
        // that is already on screen: changing it in settings must repaint what is
        // in front of you rather than wait for the next navigation. Applied only
        // when it differs from the last one, because this method runs on every
        // layout pass and a script call per pass would be work nobody asked for.
        if context.coordinator.appliedAppearance != appearance {
            context.coordinator.appliedAppearance = appearance
            webView.overrideUserInterfaceStyle = appearance.userInterfaceStyle
            // And told to report again, because the trait collection moved before
            // the page re-resolved its palette: the strips would otherwise keep
            // the previous appearance's colour until something else repainted
            // them. The hook is installed by `themeScript`, and the `&&` is what
            // makes this a no-op on a page that has not run it yet.
            webView.evaluateJavaScript("window.\(Self.themeReportHook) && window.\(Self.themeReportHook)()")
        }

        // The Behaviour tab's switch, pushed into the page that is on screen when it
        // moves: the hook reads its configuration on every send, so the next prompt
        // follows the switch with no reload. The document-start copy is replaced too,
        // after the hook and so after the script it configures, so a later load of
        // this page starts from the switch as it now stands.
        if context.coordinator.appliedPromptMetadata != promptMetadata {
            context.coordinator.appliedPromptMetadata = promptMetadata
            let statement = PromptMetadata.switchStatement(enabled: promptMetadata)
            webView.evaluateJavaScript(statement)
            if let controller = context.coordinator.contentController {
                Self.installPromptMetadataSwitch(
                    controller,
                    statement: statement,
                    previous: &context.coordinator.promptMetadataScript
                )
            }
        }

        // The frame our chrome leaves, pushed rather than only installed, because
        // the installation at document start may have run before this view was in
        // a window and before a rotation moved the insets. Skipped when they have
        // not moved, for the same reason the appearance above is.
        let frameInsets = Self.windowSafeAreaInsets(for: webView)
        let frameKey = "\(frameInsets.top)/\(frameInsets.bottom)"
        if context.coordinator.appliedFrameInset != frameKey {
            context.coordinator.appliedFrameInset = frameKey
            webView.evaluateJavaScript(AppFrameInset.setStatement(
                top: Double(frameInsets.top),
                bottom: Double(frameInsets.bottom)
            ))
        }

        // The pairing reconnect beat. Before the load guard below, because a
        // reload has to happen even though the URL has not changed: the guard
        // exists to stop a SwiftUI layout pass reloading the page under someone,
        // and a retry is the one time a reload of the same URL is exactly what is
        // wanted. Each new tick reissues the load, which re-runs the page's own
        // connect; the token handoff is reinstalled on that load through the same
        // path a first connect uses, so an approval that also rotated nothing
        // still reconnects cleanly. Guarded on the tick value so a pass that did
        // not carry a new beat does nothing.
        if context.coordinator.appliedRetryTick != pairing.retryTick {
            context.coordinator.appliedRetryTick = pairing.retryTick
            context.coordinator.rendererRecoveryPending = false
            context.coordinator.rendererRecoveryUsed = false
            if context.coordinator.requested == gateway.url {
                connection.connecting(gateway.id)
                pairing.connecting()
                if let controller = context.coordinator.contentController {
                    Self.installNativeAuth(
                        controller,
                        gatewayId: gateway.id,
                        previous: &context.coordinator.nativeAuthScript
                    )
                    Self.installDeviceIdentitySeed(
                        controller,
                        previous: &context.coordinator.deviceIdentitySeedScript
                    )
                }
                webView.reload()
            }
        }

        // A pairing code waiting for this gateway needs a load of its own even when
        // the address has not changed, because the code's bootstrap token rides
        // that load's fragment and a reload carries none.
        if PairingCodeHandoff.has(gateway.id) { context.coordinator.requested = nil }
        guard context.coordinator.requested != gateway.url else { return }
        context.coordinator.requested = gateway.url
        // Recorded before the load rather than after it, because the settings page
        // shows this row while the load is in flight: a phase set on completion
        // would only ever report the two ends of a connect and never the middle,
        // which is the state someone opening Settings to check is the one they
        // would find missing.
        connection.connecting(gateway.id)
        // The pairing state moves to connecting too, so a reload started by the
        // auto-recovery retry (see `ContentView`) clears any earlier refusal for
        // the duration of the attempt: the screen stays up because the phase is
        // driven by the socket, not by this, but a fresh attempt is honestly
        // "connecting" until the socket says otherwise.
        pairing.connecting()
        // The token handoff is reinstalled before the load, reading the stored
        // token fresh: a token the gateway has since rotated self-heals on the
        // next connect, and none is held between loads. The script runs at
        // document start on the navigation this `load` begins, before the page
        // reads the global and before it opens its socket.
        if let controller = context.coordinator.contentController {
            Self.installNativeAuth(
                controller,
                gatewayId: gateway.id,
                previous: &context.coordinator.nativeAuthScript
            )
            Self.installDeviceIdentitySeed(
                controller,
                previous: &context.coordinator.deviceIdentitySeedScript
            )
        }
        // The plain gateway URL: the credential travels in the injected global,
        // not on the address, so nothing about a real token reaches the
        // navigation URL, a request log or a Referer header.
        //
        // The one exception is a DEBUG simulator run seeded with a setup-code
        // bootstrap token: that credential is NOT the shared connect token and
        // is not carried on the native global at all, it rides the URL fragment
        // as `#bootstrapToken=` because that is the only channel the Control UI
        // reads a bootstrap token from (it exchanges it in the pairing handshake
        // rather than presenting it as the connect secret). `loadURL` is the
        // plain URL in a release build and everywhere but that one seeded run, so
        // no shipped app can ever put a token on the address.
        webView.load(URLRequest(url: Self.loadURL(gateway.url, gatewayId: gateway.id)))
    }

    /// The URL to load: the gateway's own address, except in a DEBUG simulator
    /// run seeded with a setup-code bootstrap token, where the token is merged
    /// into the fragment as `#bootstrapToken=` so the Control UI's pairing
    /// handshake picks it up. A simulator cannot be typed into by a script and
    /// has no URL scheme, so this launch seam is the only way to exercise the
    /// real pairing path end to end; it reads the token from the process
    /// environment, never a launch argument, so it stays out of the argv a
    /// process listing shows, and the whole thing is compiled out of a release
    /// build.
    ///
    /// A pairing code's bootstrap token (core/spec/pairing-code.json) rides the
    /// fragment the same way, in any build, for the one load that takes it from
    /// `PairingCodeHandoff`: it is held in memory for that load and never stored,
    /// and the page keeps its own device token from then on.
    static func loadURL(_ url: URL, gatewayId: String) -> URL {
        if let pairing = PairingCodeHandoff.take(gatewayId) {
            return GatewayURL.withBootstrapHandoff(url, pairing)
        }
        #if DEBUG
        if let bootstrap = ProcessInfo.processInfo.environment["OPENCLAW_SEED_BOOTSTRAP_TOKEN"],
           !bootstrap.isEmpty {
            return GatewayURL.withBootstrapHandoff(url, bootstrap)
        }
        #endif
        return url
    }

    /// Read the stored token and (re)install the document-start script that sets
    /// `window.__OPENCLAW_NATIVE_CONTROL_AUTH__`, so the Control UI authenticates
    /// as the operator who entered it.
    ///
    /// The token is read here and used to build the script, then dropped: it is
    /// never held on the coordinator or anywhere else, for the same reason
    /// `SettingsCredentials` hands out no getter, the value exists for the length
    /// of this call. The previous script is removed first so a reconnect does not
    /// stack a second copy that would set the global twice; only the token script
    /// is rebuilt, and the theme, client-context and affordance scripts the
    /// controller also holds are left in place.
    ///
    /// A `WKUserScript` cannot be removed one at a time, so this clears the
    /// controller and re-adds the scripts it should carry. That is why the
    /// controller is asked for its current scripts rather than the caller
    /// tracking every one: the token script is the only one that changes, and the
    /// rest are replayed exactly as they were.
    @MainActor
    static func installNativeAuth(
        _ controller: WKUserContentController,
        gatewayId: String,
        previous: inout WKUserScript?
    ) {
        let token = SettingsCredentials.values(gatewayId).token
        let script = WKUserScript(
            // The device family is read live here, on the main actor, rather than
            // taken from the constant default: an iPad in desktop mode reports the
            // same idiom the browser would, so a paired device reads the same on
            // both. This build is iPhone-only today, so it resolves to iPhone.
            source: NativeControlAuth.installation(
                token: token,
                deviceFamily: NativeControlAuth.currentDeviceFamily()
            ),
            injectionTime: .atDocumentStart,
            forMainFrameOnly: true
        )
        let kept = controller.userScripts.filter { $0 !== previous }
        controller.removeAllUserScripts()
        for existing in kept { controller.addUserScript(existing) }
        controller.addUserScript(script)
        previous = script
    }

    /// Replace the document-start configuration of the client-context hook with
    /// [statement], the same remove-and-replay `installNativeAuth` does, so the
    /// switch is one script however often it moves. It runs after the hook, whose
    /// own installation set the switch as the page was made.
    @MainActor
    static func installPromptMetadataSwitch(
        _ controller: WKUserContentController,
        statement: String,
        previous: inout WKUserScript?
    ) {
        let script = WKUserScript(source: statement, injectionTime: .atDocumentStart, forMainFrameOnly: true)
        let kept = controller.userScripts.filter { $0 !== previous }
        controller.removeAllUserScripts()
        for existing in kept { controller.addUserScript(existing) }
        controller.addUserScript(script)
        previous = script
    }

    /// Read the persisted device identity from the Keychain and (re)install the
    /// document-start script that seeds it into the page's `localStorage` before
    /// the page boots and reads it.
    ///
    /// This is what makes an approved device STAY approved across a reinstall. The
    /// gateway recognises a paired device by the keypair the page presents, and
    /// the page keeps that keypair in `localStorage`, which a `WKWebView` wipes on
    /// uninstall. The capture handler wrote the page's identity to the Keychain on
    /// a previous run; this restores it, so the reinstalled page presents the same
    /// public key and the gateway does not raise a fresh pairing request. With
    /// nothing captured yet (the first-ever launch) the seed is `null` and does
    /// nothing, and the page mints its own, which the capture then persists.
    ///
    /// Reinstalled per load, the same way and for the same reason as the token
    /// handoff: the identity is read fresh each connect, so a value captured after
    /// the last load is seeded on the next one, and the previous seed script is
    /// removed first rather than stacking a second copy. The seed writes only into
    /// an empty slot (its own guard), so a load whose page already has the
    /// identity is left untouched.
    ///
    /// A `WKUserScript` cannot be removed one at a time, so this clears the
    /// controller and re-adds the scripts it should carry, the same dance
    /// `installNativeAuth` does; only the seed script changes and the rest are
    /// replayed as they were.
    @MainActor
    static func installDeviceIdentitySeed(
        _ controller: WKUserContentController,
        previous: inout WKUserScript?
    ) {
        let identity = DeviceIdentityStore.read()
        let script = WKUserScript(
            source: DeviceIdentity.seedInstallation(identity: identity),
            injectionTime: .atDocumentStart,
            forMainFrameOnly: true
        )
        let kept = controller.userScripts.filter { $0 !== previous }
        controller.removeAllUserScripts()
        for existing in kept { controller.addUserScript(existing) }
        controller.addUserScript(script)
        previous = script
    }
}
