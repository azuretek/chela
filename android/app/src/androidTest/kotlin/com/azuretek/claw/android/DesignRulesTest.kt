package com.azuretek.claw.android

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The design rules of core/ui/CONVENTIONS.md, held on a device, on the surfaces this
 * client actually draws: the gateway page with the notice bar and the loading cover over
 * it, the strips the system bars leave, and the shared Settings and About pages.
 *
 * Each test names the rule it holds. The gateway is [FakeGateway], served from inside the
 * instrumented test, so the page's markup is the one thing each test chooses.
 */
@RunWith(AndroidJUnit4::class)
class DesignRulesTest {
    private val assets get() = Launch.context.assets
    private val marker get() = GatewayIdentity.bundled(assets).payloadAttributes.first()

    private fun signedIn(scenario: ActivityScenario<MainActivity>) {
        Launch.waitFor("the session to sign in", 30_000) {
            Launch.onMain(scenario) { a -> a.session?.state?.phase == Pairing.Phase.AUTHENTICATED && a.session?.cover?.isUp == false }
        }
    }

    /** What evaluateJavascript answered for a script that returns a string, as that string. */
    private fun text(raw: String?): String = (raw?.let { JSONTokener(it).nextValue() } as? String) ?: ""

    private fun gateway(scenario: ActivityScenario<MainActivity>, script: String) = Launch.evaluate(scenario, { it.session!!.gatewayView }, script)

    // MARK: the third rule, nothing takes focus unless by rule

    /**
     * ★ "A caret and a text buffer survive everything in the right-hand column": the
     * notice bar appearing, changing and going, and the loading cover coming up and
     * lifting, are things nobody did, so the reader's caret stays where it was in the field
     * they were typing in, with their half-typed text, and the page keeps the keyboard.
     */
    @Test
    fun aSurfaceThatAppearsOnItsOwnLeavesTheCaretAndTheTextWhereTheyWere() {
        val body = "<main><textarea id=\"draft\" rows=\"3\"></textarea></main>"
        FakeGateway(payloadAttribute = marker, openSocket = true, body = body).use { gateway ->
            gateway.socketAnswer = FakeGateway.SocketAnswer.ACCEPT
            Launch.gateway(gateway.url, "rules-token").use { scenario ->
                signedIn(scenario)
                Launch.onMain(scenario) { it.session!!.gatewayView.requestFocus() }
                assertEquals(
                    "the reader is typing in the page",
                    "true",
                    gateway(scenario, "(function () { var d = document.getElementById('draft'); d.focus(); d.value = 'half-typed'; d.setSelectionRange(4, 4); return document.activeElement === d; })()"),
                )
                val caret = "(function () { var d = document.activeElement; return JSON.stringify({ id: d && d.id, value: d && d.value, start: d && d.selectionStart, end: d && d.selectionEnd }); })()"
                fun kept(after: String) {
                    assertTrue(after + ": the gateway page no longer holds the keyboard", Launch.onMain(scenario) { it.session!!.gatewayView.hasFocus() })
                    val seen = JSONObject(text(gateway(scenario, caret)))
                    assertEquals(after + ": the field the reader was typing in", "draft", seen.optString("id"))
                    assertEquals(after + ": the reader's half-typed text", "half-typed", seen.optString("value"))
                    assertEquals(after + ": where the caret was", 4, seen.optInt("start", -1))
                    assertEquals(after + ": where the caret was", 4, seen.optInt("end", -1))
                }
                kept("before anything appeared")

                Launch.onMain(scenario) { it.notices.set("focus-rule", "A notice that arrived mid-sentence.") }
                Launch.waitFor("the bar to draw its card", 15_000) { Launch.onMain(scenario) { it.noticeLayer.bannerSize.first > 0 } }
                kept("the bar appearing")

                Launch.onMain(scenario) { it.notices.set("focus-rule", "The same notice, saying something new.") }
                Launch.waitFor("the bar to draw the new words", 10_000) {
                    Launch.evaluate(scenario, { it.noticeLayer.bannerPage!!.view }, "document.body.innerText.indexOf('something new') >= 0") == "true"
                }
                kept("the bar changing")

                Launch.onMain(scenario) { it.notices.dismiss("focus-rule") }
                Launch.waitFor("the bar to go", 10_000) { Launch.onMain(scenario) { it.noticeLayer.bannerPage == null } }
                kept("the bar going")

                Launch.onMain(scenario) { it.session!!.cover.connecting() }
                Launch.waitFor("the cover to be up", 5_000) { Launch.onMain(scenario) { it.session!!.cover.isUp } }
                kept("the cover coming up")
                Launch.onMain(scenario) { it.session!!.cover.lift() }
                kept("the cover lifting")
            }
        }
    }

    // MARK: the seventh rule, the colour flows into the strips, from ONE source

    /** The colour at a strip in [shot]: the commonest of a row of samples, so an icon in the bar does not decide it. */
    private fun drawn(shot: android.graphics.Bitmap, y: (Int) -> Int, xs: (Int) -> List<Int>): Int {
        val row = y(shot.height).coerceIn(0, shot.height - 1)
        return xs(shot.width).map { shot.getPixel(it.coerceIn(0, shot.width - 1), row) and 0xFFFFFF }.groupingBy { it }.eachCount().maxByOrNull { it.value }!!.key
    }

    private fun near(a: Int, b: Int, tolerance: Int): Boolean =
        listOf(16, 8, 0).all { shift -> Math.abs(((a shr shift) and 0xFF) - ((b shr shift) and 0xFF)) <= tolerance }

    private fun hex(colour: Int?): String = if (colour == null) "nothing" else String.format("#%06x", colour and 0xFFFFFF)

    /** Block until the window has drawn two frames after this call, so a screenshot taken next shows what is set now. */
    private fun twoFramesDrawn(scenario: ActivityScenario<MainActivity>) {
        val drawn = java.util.concurrent.CountDownLatch(1)
        Launch.onMain(scenario) { a ->
            val decor = a.window.decorView
            decor.invalidate()
            decor.postOnAnimation { decor.invalidate(); decor.postOnAnimation { drawn.countDown() } }
        }
        assertTrue("the window drew no frames", drawn.await(5, java.util.concurrent.TimeUnit.SECONDS))
    }

    /**
     * Both strips, top and bottom, read off ONE screenshot and held to [expected]. The
     * caller has already waited, on the view, for the colour to be set; this waits for it
     * to be drawn. Two frames of the window is when the app has drawn it, not when the
     * screen shows it: the screen is composed after, and on an emulator that renders in
     * the guest the first capture after a launch can still be black (#241). So the screen
     * is captured again, at most every half second for five seconds, until both strips
     * show [expected], and a strip still drawn otherwise then fails with what it showed.
     * The captures are spaced because a full-screen capture is the heaviest thing this
     * suite asks of the emulator; a screen that is already right takes one.
     */
    private fun stripsAre(scenario: ActivityScenario<MainActivity>, expected: Int, after: String) {
        val insets = Launch.onMain(scenario) { a -> (a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)).let { it.paddingTop to it.paddingBottom } }
        assertTrue("the page is laid out inside the system bars, so there is a strip above it", insets.first > 0)
        twoFramesDrawn(scenario)
        val until = SystemClock.uptimeMillis() + 5_000
        var top = 0
        var bottom = 0
        while (true) {
            val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            assertTrue(after + ": no screenshot could be taken", shot != null)
            try {
                top = drawn(shot!!, { insets.first / 2 }) { w -> (35..65 step 3).map { w * it / 100 } }
                bottom = if (insets.second > 0) drawn(shot, { h -> h - insets.second / 2 }) { w -> (5..30 step 3).map { w * it / 100 } } else top
            } finally {
                shot?.recycle()
            }
            if ((near(top, expected, 6) && near(bottom, expected, 6)) || SystemClock.uptimeMillis() >= until) break
            Thread.sleep(500)
        }
        assertTrue(after + ": the top strip is drawn " + hex(top) + ", not " + hex(expected), near(top, expected, 6))
        assertTrue(after + ": the bottom strip is drawn " + hex(bottom) + ", not " + hex(expected), near(bottom, expected, 6))
    }

    /** Wait for the strips to reach [expected], and say what they and the page held when they did not. */
    private fun follows(scenario: ActivityScenario<MainActivity>, expected: Int, tolerance: Int, what: String) {
        val until = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < until) {
            if (Launch.onMain(scenario) { it.stripColour }?.let { near(it, expected, tolerance) } == true) return
            Thread.sleep(100)
        }
        val page = text(gateway(scenario, "(function () { var p = document.createElement('span'); p.style.backgroundColor = 'var(--bg)'; document.documentElement.appendChild(p); var v = getComputedStyle(p).backgroundColor; p.remove(); var c = document.createElement('canvas').getContext('2d'); c.fillStyle = v; c.fillRect(0, 0, 1, 1); return v + ' painted ' + Array.prototype.slice.call(c.getImageData(0, 0, 1, 1).data).join(','); })()"))
        throw AssertionError(what + ": wanted " + hex(expected) + ", the strips are " + hex(Launch.onMain(scenario) { it.stripColour }) + ", the page computes " + page)
    }

    /** OKLCH to sRGB, by the CSS Color 4 matrices, so the expectation is not the page's own conversion. */
    private fun oklch(l: Double, c: Double, hue: Double): Int {
        val a = c * Math.cos(Math.toRadians(hue))
        val b = c * Math.sin(Math.toRadians(hue))
        val l1 = Math.pow(l + 0.3963377774 * a + 0.2158037573 * b, 3.0)
        val m1 = Math.pow(l - 0.1055613458 * a - 0.0638541728 * b, 3.0)
        val s1 = Math.pow(l - 0.0894841775 * a - 1.2914855480 * b, 3.0)
        val linear = doubleArrayOf(
            4.0767416621 * l1 - 3.3077115913 * m1 + 0.2309699292 * s1,
            -1.2684380046 * l1 + 2.6097574011 * m1 - 0.3413193965 * s1,
            -0.0041960863 * l1 - 0.7034186147 * m1 + 1.7076147010 * s1,
        )
        val channels = linear.map { x ->
            val v = if (x <= 0.0031308) 12.92 * x else 1.055 * Math.pow(x, 1 / 2.4) - 0.055
            Math.round(v.coerceIn(0.0, 1.0) * 255).toInt()
        }
        return StripColour.argb(channels[0], channels[1], channels[2])
    }

    /**
     * ★ The strips the system bars leave above and below the gateway page are ONE colour,
     * and it is the page's own computed background: on load, after the Control UI's theme
     * picker rewrites its root's mode attribute, and after an imported custom theme
     * (authored in oklch(), as tweakcn writes one) is rewritten in its style tag with no
     * attribute changing at all, which is the leg the iPhone's CustomThemeFollowTests
     * names. Read off the screen as drawn, not only off the view. The custom theme's
     * selector outranks the fixture's own light rule, as a theme that is in force does.
     */
    @Test
    fun theStripsAboveAndBelowThePageArePaintedFromItsOwnBackground() {
        val body = "<style>:root { --bg: rgb(29, 34, 48); } :root[data-theme-mode='light'] { --bg: #f2ede4; } html, body { margin: 0; height: 100%; background: var(--bg); }</style><main>The gateway page</main>"
        FakeGateway(payloadAttribute = marker, openSocket = true, body = body).use { gateway ->
            gateway.socketAnswer = FakeGateway.SocketAnswer.ACCEPT
            Launch.gateway(gateway.url, "rules-token").use { scenario ->
                signedIn(scenario)
                val dark = StripColour.argb(29, 34, 48)
                Launch.waitFor("the page's background to reach the strips", 10_000) { Launch.onMain(scenario) { it.stripColour } == dark }
                stripsAre(scenario, dark, "on load")

                gateway(scenario, "document.documentElement.setAttribute('data-theme-mode', 'light'); true")
                val light = StripColour.argb(0xf2, 0xed, 0xe4)
                Launch.waitFor("the strips to follow the theme picker", 10_000) { Launch.onMain(scenario) { it.stripColour } == light }
                stripsAre(scenario, light, "after the mode attribute changed")

                gateway(
                    scenario,
                    "(function () { var tag = document.createElement('style'); tag.id = 'openclaw-custom-theme'; tag.textContent = \"html:root[data-theme='custom'] { --bg: oklch(0.45 0.12 30); }\"; document.head.appendChild(tag); document.documentElement.setAttribute('data-theme', 'custom'); return true; })()",
                )
                val first = oklch(0.45, 0.12, 30.0)
                follows(scenario, first, 2, "the strips following a custom theme")
                stripsAre(scenario, first, "after a custom theme was imported")

                gateway(scenario, "document.getElementById('openclaw-custom-theme').textContent = \"html:root[data-theme='custom'] { --bg: oklch(0.8 0.05 200); }\"; true")
                val second = oklch(0.8, 0.05, 200.0)
                follows(scenario, second, 2, "the strips following the custom theme rewritten in place")
                stripsAre(scenario, second, "after the custom theme's tag was rewritten with no attribute changing")
            }
        }
    }

    // MARK: the eighth rule, a transient state is held long enough to read

    /**
     * ★ A press of About's Check for updates whose answer arrives at once still shows
     * "Checking…" for the floor (motion.minVisibleMs in core/spec/tokens.json), measured on
     * the page as drawn: the answer is the host's own, this build's "cannot be checked"
     * line with no updater, so it lands within a frame or two of the press.
     */
    @Test
    fun aCheckWhoseAnswerArrivesAtOnceIsStillShownForTheFloor() {
        val floor = JSONObject(BundledSpec.text(assets, "spec/tokens.json")).getJSONObject("motion").getInt("minVisibleMs")
        FakeGateway(payloadAttribute = marker, openSocket = true, body = "<main>The gateway page</main>").use { gateway ->
            gateway.socketAnswer = FakeGateway.SocketAnswer.ACCEPT
            Launch.gateway(gateway.url, "rules-token").use { scenario ->
                signedIn(scenario)
                Launch.onMain(scenario) { it.about.updater = null; it.openSettings(tab = null); it.openAbout() }
                val about = { script: String -> Launch.evaluate(scenario, { it.aboutSurface!!.view }, script) }
                // The button is in the HTML, so it exists and is enabled as soon as the page is
                // parsed up to it, before about.js (a script at the end of the body) has run and
                // attached its click handler. A press in that gap does nothing, and the check
                // below read "Check for updates" (#241). Past the loading state the parser has
                // run every script in the body, so the handler is attached.
                Launch.waitFor("About's check button", 15_000) {
                    about("document.readyState !== 'loading' && !!document.getElementById('check') && !document.getElementById('check').disabled") == "true"
                }
                val pressed = about(
                    "(function () { var b = document.getElementById('check'); window.__rest = b.textContent; window.__marks = [];" +
                        " new MutationObserver(function () { window.__marks.push([performance.now(), b.textContent]); }).observe(b, { childList: true, characterData: true, subtree: true });" +
                        " var push = window.__chelaAboutChanged; window.__chelaAboutChanged = function () { if (!window.__answeredAt) { window.__answeredAt = performance.now(); } return push.apply(this, arguments); };" +
                        " window.__pressedAt = performance.now(); b.click(); return b.textContent; })()",
                )
                assertTrue("the press put Checking on the button: " + pressed, text(pressed).startsWith("Checking"))
                Launch.waitFor("the button to come back", floor + 10_000L) { about("document.getElementById('check').textContent === window.__rest") == "true" }
                val seen = JSONObject(text(about("JSON.stringify({ pressed: window.__pressedAt, answered: window.__answeredAt || 0, marks: window.__marks, rest: window.__rest })")))
                val pressedAt = seen.getDouble("pressed")
                val answered = seen.getDouble("answered") - pressedAt
                assertTrue("the answer arrived " + answered + " ms after the press, so the floor was not what held it", seen.getDouble("answered") > 0 && answered < floor / 2.0)
                val marks = seen.getJSONArray("marks")
                val back = (0 until marks.length()).map { marks.getJSONArray(it) }.last { it.getString(1) == seen.getString("rest") }.getDouble(0) - pressedAt
                assertTrue("Checking was on screen for " + back + " ms, under the " + floor + " ms floor", back >= floor - 20)
            }
        }
    }

    // MARK: what counts as a transition: every transition runs in both directions

    /** Close [surface] with its own control and answer how long its view stayed on the window after the press, and how long its page said its departure takes. */
    private fun departure(scenario: ActivityScenario<MainActivity>, surface: (MainActivity) -> SharedPage?): Pair<Long, Double> {
        val page = Launch.onMain(scenario) { surface(it) }!!
        val leave = Launch.evaluate(scenario, { page.view }, "(function () { var s = window.clawSurface; return s.reducedMotion() ? s.durationMs('--duration-fast') : s.durationMs('--surface-leave'); })()")!!.toDouble()
        val detachedAt = java.util.concurrent.atomic.AtomicLong(0L)
        Launch.onMain(scenario) {
            page.view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) { detachedAt.compareAndSet(0L, SystemClock.uptimeMillis()) }
            })
        }
        val pressedAt = SystemClock.uptimeMillis()
        Launch.evaluate(scenario, { page.view }, "document.getElementById('close').click(); true")
        Launch.waitFor("the surface to be taken away", SharedPage.LEAVE_CEILING_MS + 5_000) { detachedAt.get() != 0L }
        return (detachedAt.get() - pressedAt) to leave
    }

    /**
     * ★ A surface the reader closes LEAVES rather than vanishing: its page plays its own
     * departure (ui/surface.js leave()) and the view stays on the window until it has, for
     * Settings and for About, as the desktop's leaveSurface() holds its views. A view
     * removed on the tick of the press never paints a frame of its departure, which is
     * half a transition. Whatever the departure is (a sheet's slide, or the fade reduced
     * motion stands in with), the wait is the page's own answer.
     */
    @Test
    fun aSurfaceTheReaderClosesPlaysItsOwnDepartureBeforeItGoes() {
        FakeGateway(payloadAttribute = marker, openSocket = true, body = "<main>The gateway page</main>").use { gateway ->
            gateway.socketAnswer = FakeGateway.SocketAnswer.ACCEPT
            Launch.gateway(gateway.url, "rules-token").use { scenario ->
                signedIn(scenario)
                Launch.onMain(scenario) { it.openSettings(tab = null) }
                Launch.waitFor("Settings' close control", 15_000) {
                    Launch.evaluate(scenario, { it.settings!!.view }, "!!window.clawSurface && !!document.getElementById('close') && !document.getElementById('close').hidden") == "true"
                }
                Launch.onMain(scenario) { it.openAbout() }
                Launch.waitFor("About's close control", 15_000) {
                    Launch.evaluate(scenario, { it.aboutSurface!!.view }, "!!window.clawSurface && !!document.getElementById('close')") == "true"
                }
                val (aboutStayed, aboutLeave) = departure(scenario) { it.aboutSurface }
                assertTrue("About was taken away " + aboutStayed + " ms after the press, before its " + aboutLeave + " ms departure", aboutLeave > 0 && aboutStayed >= aboutLeave)
                assertTrue("About's close goes back to Settings", Launch.onMain(scenario) { it.aboutSurface == null && it.settings != null })

                val (settingsStayed, settingsLeave) = departure(scenario) { it.settings }
                assertTrue("Settings was taken away " + settingsStayed + " ms after the press, before its " + settingsLeave + " ms departure", settingsLeave > 0 && settingsStayed >= settingsLeave)
                assertTrue("Settings closes onto the page", Launch.onMain(scenario) { it.settings == null && it.session != null })
                assertTrue("and never past the ceiling", settingsStayed < SharedPage.LEAVE_CEILING_MS + 1_000)
            }
        }
    }

    // MARK: the ninth and tenth rules, measured on the rendered pages

    /**
     * What the desktop's prove-settings-overflow.mjs and prove-about-overflow.mjs measure,
     * on the page as this client draws it: how far the document and the body scroll
     * sideways, any of our scroll containers that scrolls sideways, and every element
     * holding text that a box clips at the bottom (a `.result` line, or anything whose
     * overflow hides). The worst offenders are named so a failure says where.
     */
    private val layout = """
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
            var name = (el.id ? '#' + el.id : el.tagName.toLowerCase()) + (typeof el.className === 'string' && el.className ? '.' + el.className.trim().split(/\s+/)[0] : '');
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
    """.trimIndent()

    /** A long, near-unbreakable string, the trap the ninth rule names: a build line, a path, a tailnet address. */
    private val unbroken = "0.0.1-dev.291.810552323b9be44ce0d53dcf98897c0c7c6abef25c45308117-dirty+built.2026-12-20T03:34:00Z"

    /** Measure [view] at the reading scale [scale], once the page has settled. */
    private fun measured(scenario: ActivityScenario<MainActivity>, view: (MainActivity) -> android.webkit.WebView, scale: Double): JSONObject {
        Launch.evaluate(
            scenario,
            view,
            "(function () { window.__settled = false; document.documentElement.style.setProperty('--control-ui-text-scale', '" + scale + "');" +
                " document.querySelectorAll('.result').forEach(function (r) { if (!r.textContent.trim()) { r.textContent = 'Connected. The gateway answered and this device is paired with it.'; } });" +
                " for (var a of document.getAnimations()) { try { a.finish(); } catch (e) {} }" +
                " requestAnimationFrame(function () { requestAnimationFrame(function () { window.__settled = true; }); }); return true; })()",
        )
        Launch.waitFor("the page to settle at scale " + scale, 5_000) { Launch.evaluate(scenario, view, "window.__settled === true") == "true" }
        return JSONObject(text(Launch.evaluate(scenario, view, layout)))
    }

    /** The probe can see what it is looking for: a string that refuses to wrap and a box too short for its line both register, and are then taken away. */
    private fun probeBites(scenario: ActivityScenario<MainActivity>, view: (MainActivity) -> android.webkit.WebView) {
        Launch.evaluate(
            scenario,
            view,
            "(function () { var w = document.createElement('div'); w.id = 'probe-wide'; w.style.whiteSpace = 'nowrap'; w.textContent = " + JsonText.quote(unbroken + unbroken) + "; document.body.appendChild(w);" +
                " var c = document.createElement('div'); c.id = 'probe-clip'; c.style.cssText = 'height:8px;overflow:hidden;font-size:16px'; c.textContent = 'cut off'; document.body.appendChild(c); return true; })()",
        )
        val seen = JSONObject(text(Launch.evaluate(scenario, view, layout)))
        assertTrue("the probe did not see a string that refuses to wrap: $seen", seen.getInt("doc") > 0 || seen.getInt("body") > 0 || seen.getJSONArray("over").toString().contains("probe-wide"))
        assertTrue("the probe did not see a clipped line: $seen", seen.getJSONArray("clipped").toString().contains("probe-clip"))
        Launch.evaluate(scenario, view, "document.getElementById('probe-wide').remove(); document.getElementById('probe-clip').remove(); true")
    }

    private fun tabs(scenario: ActivityScenario<MainActivity>): List<String> {
        val raw = text(Launch.evaluate(scenario, { it.settings!!.view }, "JSON.stringify([].map.call(document.querySelectorAll('[role=tab]'), function (t) { return t.hidden ? '' : t.id; }).filter(Boolean))"))
        val list = JSONArray(raw)
        return (0 until list.length()).map { list.getString(it) }
    }

    /**
     * The gateway Settings lists and the gateway About names carry long, near-unbreakable
     * strings (a tailnet address, a dev build's version and commit), and Settings and About
     * are measured on every tab at reading scale 1 and 1.5: no surface scrolls sideways
     * (the ninth rule) and no box clips the text it holds (the tenth).
     */
    private fun eachSurface(check: (String, JSONObject) -> Unit) {
        val identity = "window.__NUCLEO_GATEWAY_IDENTITY__ = { product: 'Nucleo', gateway: { version: " + JsonText.quote(unbroken) + ", commit: '9be44ce0d53dcf98897c0c7c6abef25c45308117', openclawVersion: '2026.12.20' } };"
        FakeGateway(payloadAttribute = marker, openSocket = true, body = "<script>" + identity + "</script><main>The gateway page</main>").use { gateway ->
            gateway.socketAnswer = FakeGateway.SocketAnswer.ACCEPT
            Launch.gateway(gateway.url, "rules-token").use { scenario ->
                signedIn(scenario)
                Launch.onMain(scenario) { it.store.add("Atlas-gateway-on-a-long-hostname-with-no-spaces", "https://home-host-with-a-long-machine-name.tailnet1234567.ts.net:18789/control") }
                Launch.onMain(scenario) { it.openSettings(tab = null) }
                val settings = { a: MainActivity -> a.settings!!.view }
                Launch.waitFor("Settings to draw the long gateway", 15_000) {
                    Launch.evaluate(scenario, settings, "document.body.innerText.indexOf('tailnet1234567') >= 0") == "true"
                }
                probeBites(scenario, settings)
                for (tab in tabs(scenario)) {
                    Launch.waitFor("the " + tab + " panel", 10_000) {
                        Launch.evaluate(scenario, settings, "document.getElementById('" + tab + "').click(); document.getElementById('" + tab + "').getAttribute('aria-selected') === 'true'") == "true"
                    }
                    for (scale in listOf(1.0, 1.5)) check("Settings, " + tab + ", at " + scale, measured(scenario, settings, scale))
                }
                Launch.onMain(scenario) { it.openAbout() }
                val about = { a: MainActivity -> a.aboutSurface!!.view }
                Launch.waitFor("About to name the gateway", 15_000) {
                    Launch.evaluate(scenario, about, "document.body.innerText.indexOf('2026.12.20') >= 0") == "true"
                }
                Launch.onMain(scenario) { it.about.report("Updates: dev channel, installed automatically; last checked just now, and this build is the newest one there is.") }
                probeBites(scenario, about)
                for (scale in listOf(1.0, 1.5)) check("About at " + scale, measured(scenario, about, scale))
            }
        }
    }

    /** ★ The ninth rule: no surface scrolls sideways, whatever it holds and at either reading scale. */
    @Test
    fun noSurfaceOfOursScrollsSidewaysAtEitherReadingScale() {
        eachSurface { where, seen ->
            assertEquals(where + ": the document scrolls sideways; past the edge: " + seen.getJSONArray("over"), 0, seen.getInt("doc"))
            assertEquals(where + ": the body scrolls sideways; past the edge: " + seen.getJSONArray("over"), 0, seen.getInt("body"))
            assertEquals(where + ": a container of ours scrolls sideways", "[]", seen.getJSONArray("sideways").toString())
        }
    }

    /** ★ The tenth rule: a fixed box never clips scaled text, at either reading scale. */
    @Test
    fun noBoxOnOurSurfacesClipsTheTextItHoldsAtEitherReadingScale() {
        eachSurface { where, seen ->
            assertEquals(where + ": text clipped by its box", "[]", seen.getJSONArray("clipped").toString())
        }
    }
}
