package com.azuretek.claw.android

import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The gateway page hosted in full, on a device: the shared scripts are on the page before
 * its own script runs, a chat.send after a reconnect leaves without the marker the
 * gateway refuses, a chat.send carries this client's context block once the Behaviour
 * tab's switch is on and not before, the published frame moves with the app's chrome, the
 * page's own App settings control opens Settings, and coming back to the front asks the
 * page to recheck its socket.
 *
 * The script names come from the specs the app bundles, read through the same loader the
 * app uses, so a renamed global fails here rather than passing on a stale string.
 */
@RunWith(AndroidJUnit4::class)
class HostedPageTest {
    private val assets get() = Launch.context.assets
    private val marker get() = GatewayIdentity.bundled(assets).payloadAttributes.first()
    private val shim get() = ReconnectResumeShim(JSONObject(BundledSpec.text(assets, ReconnectResumeShim.SPEC)))
    private val outbox get() = OutboxReconcile(JSONObject(BundledSpec.text(assets, OutboxReconcile.SPEC)))
    private val frame get() = AppFrameInset(JSONObject(BundledSpec.text(assets, AppFrameInset.SPEC)))
    private val affordance get() = AppSettingsAffordance(JSONObject(BundledSpec.text(assets, AppSettingsAffordance.SPEC)), "Núcleo")

    private fun signedIn(gateway: FakeGateway, scenario: androidx.test.core.app.ActivityScenario<MainActivity>) {
        Launch.waitFor("the session to sign in", 30_000) {
            Launch.onMain(scenario) { a -> a.session?.state?.phase == Pairing.Phase.AUTHENTICATED && a.session?.cover?.isUp == false }
        }
    }

    @Test
    fun theSharedScriptsAreOnThePageBeforeItsOwnScriptRuns() {
        // Read by the page's own head script, which runs before any of the page's markup:
        // what it sees is what document start installed.
        val probe = "({ shim: typeof window.__clawReconnectResumeShimInstalled, outbox: typeof window." + outbox.global +
            ", frame: typeof (window." + frame.global + " && window." + frame.global + ".set)" +
            ", affordance: typeof (window." + affordance.global + " && window." + affordance.global + ".open)" +
            ", handler: typeof (window.webkit && window.webkit.messageHandlers && window.webkit.messageHandlers." + AppSettingsAffordance.MESSAGE_NAME + ") })"
        FakeGateway(payloadAttribute = marker, probe = probe).use { gateway ->
            Launch.gateway(gateway.url, "hosted-token").use {
                Launch.waitFor("the page to report what it found", 30_000) { gateway.reports.any { r -> r.has("probe") } }
                val seen = gateway.reports.first { r -> r.has("probe") }.getJSONObject("probe")
                assertEquals("the reconnect-resume shim", "boolean", seen.getString("shim"))
                assertFalse("the outbox reconcile", seen.getString("outbox") == "undefined")
                assertEquals("the frame setter", "function", seen.getString("frame"))
                assertEquals("the App settings bridge", "function", seen.getString("affordance"))
                assertEquals("the handler the bridge posts to", "object", seen.getString("handler"))
            }
        }
    }

    @Test
    fun aChatSendAfterAReconnectLeavesWithoutTheMarkerTheGatewayRefuses() {
        val reserved = shim.reservedProperty
        val send = "socket.send(JSON.stringify({ type: 'req', id: 'resume-1', method: " + JsonText.quote(shim.method) +
            ", params: { sessionKey: 'main', message: 'hello', " + reserved + ": true } }));" +
            " socket.send(JSON.stringify({ type: 'req', id: 'other-1', method: 'sessions.list', params: { " + reserved + ": true } }));"
        FakeGateway(payloadAttribute = marker, openSocket = true, onSocketOpen = send).use { gateway ->
            gateway.socketAnswer = FakeGateway.SocketAnswer.ACCEPT
            Launch.gateway(gateway.url, "hosted-token").use {
                Launch.waitFor("both frames to reach the gateway", 30_000) {
                    gateway.frames.count { f -> f.contains("resume-1") || f.contains("other-1") } >= 2
                }
                val resumed = JSONObject(gateway.frames.first { f -> f.contains("resume-1") })
                val params = resumed.getJSONObject("params")
                assertFalse("the chat.send still carried " + reserved, params.has(reserved))
                assertEquals("the rest of the send is untouched", "hello", params.getString("message"))
                val other = JSONObject(gateway.frames.first { f -> f.contains("other-1") })
                assertTrue("a frame that is not a chat.send is left alone", other.getJSONObject("params").has(reserved))
            }
        }
    }

    @Test
    fun aChatSendCarriesThisClientsContextOnceTheBehaviourSwitchIsOn() {
        val prompt = PromptMetadata(JSONObject(BundledSpec.text(assets, PromptMetadata.SPEC)))
        FakeGateway(payloadAttribute = marker, openSocket = true).use { gateway ->
            gateway.socketAnswer = FakeGateway.SocketAnswer.ACCEPT
            Launch.gateway(gateway.url, "hosted-token").use { scenario ->
                signedIn(gateway, scenario)
                // Sent through the page's own socket, so the frame passes every hook the page carries.
                fun sent(id: String, message: String): String {
                    val send = "window.__socket.send(JSON.stringify({ type: 'req', id: " + JsonText.quote(id) +
                        ", method: 'chat.send', params: { sessionKey: 'main', message: " + JsonText.quote(message) + " } })); true"
                    assertEquals("true", Launch.evaluate(scenario, { it.session!!.gatewayView }, send))
                    Launch.waitFor("the frame " + id + " to reach the gateway", 10_000) { gateway.frames.any { f -> f.contains(JsonText.quote(id)) } }
                    return JSONObject(gateway.frames.first { f -> f.contains(JsonText.quote(id)) }).getJSONObject("params").getString("message")
                }
                assertFalse("off until the reader turns it on", Launch.onMain(scenario) { it.store.config.promptMetadata })
                assertEquals("with the switch off the prompt leaves as it was typed", "hello", sent("ctx-off", "hello"))

                // The switch is the shared Settings page's own, on this client's Behaviour tab.
                val settings = { script: String -> Launch.evaluate(scenario, { it.settings!!.view }, script) }
                Launch.onMain(scenario) { it.openSettings(tab = null) }
                Launch.waitFor("Settings over the page", 15_000) { Launch.onMain(scenario) { it.settings != null } }
                // The tab button is in the markup before the page has its first state, and a
                // press then does nothing, so the press is repeated until the panel opens: it
                // opens only once the surface this host hands over grants the tab.
                Launch.waitFor("the Behaviour tab to open on its panel", 15_000) {
                    settings("document.getElementById('tab-behaviour').click(); !document.getElementById('panel-behaviour').hidden") == "true"
                }
                assertEquals("the switch starts off", "false", settings("document.getElementById('promptMetadata').checked"))
                settings("document.getElementById('promptMetadata').click(); true")
                Launch.waitFor("the switch to be stored", 10_000) { Launch.onMain(scenario) { it.store.config.promptMetadata } }
                settings("document.getElementById('close').click(); true")
                Launch.waitFor("Settings to close onto the page", 10_000) { Launch.onMain(scenario) { it.settings == null } }

                // The same live page, not a reload: the hook re-reads its configuration per send.
                val block = Launch.onMain(scenario) { it.session!!.promptBlock }
                assertTrue(block, block.startsWith(prompt.header() + "\n"))
                assertTrue(block, block.contains("\nclient: " + Naming.product(assets) + " (" + Naming.client(assets) + ")"))
                assertTrue(block, block.contains("\nos: Android "))
                assertFalse("a phone reports no OS account", block.contains("\nuser: "))
                assertEquals("the block, a blank line, then the words", block + "\n\nhello", sent("ctx-on", "hello"))
                assertEquals("a slash command stays a command", "/status", sent("ctx-command", "/status"))
                assertEquals("the page was not reloaded to get there", 1, gateway.reports.count { it.has("auth") })

                // And off again, from the store the switch writes.
                Launch.onMain(scenario) { it.store.setPromptMetadata(false) }
                assertEquals("hello again", sent("ctx-off-again", "hello again"))
            }
        }
    }

    @Test
    fun theFrameThePagePublishesMovesWithTheAppsChrome() {
        FakeGateway(payloadAttribute = marker, openSocket = true).use { gateway ->
            gateway.socketAnswer = FakeGateway.SocketAnswer.ACCEPT
            Launch.gateway(gateway.url, "hosted-token").use { scenario ->
                signedIn(gateway, scenario)
                val top = frame.properties.getValue("top")
                val read = "getComputedStyle(document.documentElement).getPropertyValue(" + JsonText.quote(top) + ").trim()"
                assertEquals("the page is laid out inside the system bars, so nothing is drawn over it at first", "\"0px\"", Launch.evaluate(scenario, { it.session!!.gatewayView }, read))
                Launch.onMain(scenario) { it.session!!.setFrame(24.0, 0.0) }
                Launch.waitFor("the published top edge to move", 5_000) {
                    Launch.evaluate(scenario, { it.session!!.gatewayView }, read) == "\"24px\""
                }
            }
        }
    }

    @Test
    fun thePagesOwnAppSettingsControlOpensSettingsOverIt() {
        FakeGateway(payloadAttribute = marker, openSocket = true).use { gateway ->
            gateway.socketAnswer = FakeGateway.SocketAnswer.ACCEPT
            Launch.gateway(gateway.url, "hosted-token").use { scenario ->
                signedIn(gateway, scenario)
                assertTrue(Launch.onMain(scenario) { it.settings == null })
                Launch.evaluate(scenario, { it.session!!.gatewayView }, "window." + affordance.global + ".open(); true")
                Launch.waitFor("Settings over the gateway page", 10_000) {
                    Launch.onMain(scenario) { a -> a.settings != null && a.settings?.asPage == false && a.session != null }
                }
                // And its own way out goes back to the page. The control is in the HTML, shown
                // and enabled as soon as the parser reaches it, before settings.js (a script
                // at the end of the body) has attached its click handler, and a press in that
                // gap does nothing (#241). Past the loading state every body script has run.
                Launch.waitFor("the page's close control", 10_000) {
                    Launch.evaluate(scenario, { it.settings!!.view }, "document.readyState !== 'loading' && !!document.getElementById('close') && !document.getElementById('close').hidden") == "true"
                }
                Launch.evaluate(scenario, { it.settings!!.view }, "document.getElementById('close').click(); true")
                Launch.waitFor("Settings to close onto the page", 10_000) { Launch.onMain(scenario) { it.settings == null } }
            }
        }
    }

    /**
     * The cover is held until the page has PAINTED, on the shared probe
     * (core/spec/render-ready.json): a page that draws something is revealed on its
     * paint, and one that draws nothing is let go by the spec's backstop rather than held
     * forever. The iPhone's PageCoverTests assert the same two paths on its gate.
     */
    @Test
    fun theCoverWaitsForThePagesFirstPaint() {
        val backstop = RenderReady(JSONObject(BundledSpec.text(assets, "spec/render-ready.json"))).backstopMs
        FakeGateway(payloadAttribute = marker, openSocket = true, body = "<main>The gateway page</main>").use { gateway ->
            gateway.socketAnswer = FakeGateway.SocketAnswer.ACCEPT
            Launch.gateway(gateway.url, "hosted-token").use { scenario ->
                signedIn(gateway, scenario)
                assertEquals("the cover lifted on the page's paint", "rendered", Launch.onMain(scenario) { it.session!!.paint.lastLift })
            }
        }
        FakeGateway(payloadAttribute = marker, openSocket = true).use { gateway ->
            gateway.socketAnswer = FakeGateway.SocketAnswer.ACCEPT
            Launch.gateway(gateway.url, "hosted-token").use { scenario ->
                Launch.waitFor("the session to open", 30_000) { Launch.onMain(scenario) { a -> a.session?.state?.phase == Pairing.Phase.AUTHENTICATED } }
                assertTrue("a page that has drawn nothing is still covered", Launch.onMain(scenario) { it.session!!.cover.isUp })
                Launch.waitFor("the backstop to let go", backstop + 10_000) { Launch.onMain(scenario) { it.session!!.cover.isUp == false } }
                assertEquals("backstop", Launch.onMain(scenario) { it.session!!.paint.lastLift })
            }
        }
    }

    /** The line under the bar is pushed by the host, one of the spec's own (core/spec/quips.json). */
    @Test
    fun theLineUnderTheBarIsOneOfTheSpecsQuips() {
        val quips = Quips(JSONObject(BundledSpec.text(assets, "spec/quips.json")))
        FakeGateway(payloadAttribute = marker).use { gateway ->
            Launch.gateway(gateway.url, "hosted-token").use { scenario ->
                var shown: String? = null
                Launch.waitFor("a quip under the bar", 10_000) {
                    shown = Launch.evaluate(scenario, { it.session!!.cover.view }, "document.getElementById('quip').textContent")
                    shown != null && quips.all.any { JsonText.quote(it) == shown }
                }
                assertTrue(Launch.onMain(scenario) { it.session!!.cover.isUp })
            }
        }
    }

    /**
     * Settings is drawn in the appearance the gateway page resolved for its palette
     * (core/fixtures/appearance.json's rule): a page that resolved dark gives Settings a
     * dark prefers-color-scheme, and one that resolved light a light one, whatever the
     * device is in. Substitutes the web view's context configuration for the iPhone's
     * overrideUserInterfaceStyle.
     */
    @Test
    fun settingsIsDrawnInTheAppearanceThePageResolved() {
        val cases = JSONObject(Launch.context.assets.open("fixtures/appearance.json").bufferedReader().use { it.readText() }).getJSONArray("cases")
        for (mode in listOf("dark", "light")) {
            val expected = (0 until cases.length()).map { cases.getJSONObject(it) }.first { it.getJSONObject("input").optString("mode") == mode }.getString("output")
            val markup = "<script>document.documentElement.setAttribute('data-theme-mode', " + JsonText.quote(mode) + ");</script><main>The gateway page</main>"
            FakeGateway(payloadAttribute = marker, openSocket = true, body = markup).use { gateway ->
                gateway.socketAnswer = FakeGateway.SocketAnswer.ACCEPT
                Launch.gateway(gateway.url, "hosted-token").use { scenario ->
                    signedIn(gateway, scenario)
                    Launch.waitFor("the page's appearance to be read", 10_000) { Launch.onMain(scenario) { it.session!!.pageScheme == expected } }
                    Launch.evaluate(scenario, { it.session!!.gatewayView }, "window." + affordance.global + ".open(); true")
                    Launch.waitFor("Settings over the gateway page", 10_000) { Launch.onMain(scenario) { it.settings != null } }
                    Launch.waitFor("Settings drawn in " + expected, 10_000) {
                        Launch.evaluate(scenario, { it.settings!!.view }, "matchMedia('(prefers-color-scheme: dark)').matches") == (if (expected == "dark") "true" else "false")
                    }
                }
            }
        }
    }

    /**
     * About names the gateway in front of the reader, read live off its page (the shared
     * read in core/spec/client-identity.json), not the bundled pin the iPhone's
     * AboutHostTests keeps out of its bundle. Substitutes a fake gateway's published
     * identity for a live one.
     */
    @Test
    fun aboutNamesTheGatewayReadLiveOffItsPage() {
        val read = ClientIdentity.gatewayRead(JSONObject(BundledSpec.text(assets, "spec/client-identity.json")))
        assertTrue("the shared read is bundled", read.contains("__NUCLEO_GATEWAY_IDENTITY__"))
        val identity = "window.__NUCLEO_GATEWAY_IDENTITY__ = { product: 'Nucleo', gateway: { version: '0.0.1-dev.150', commit: '9be44ce0d5', openclawVersion: '2026.12.20' } };"
        FakeGateway(payloadAttribute = marker, openSocket = true, body = "<script>" + identity + "</script><main>The gateway page</main>").use { gateway ->
            gateway.socketAnswer = FakeGateway.SocketAnswer.ACCEPT
            Launch.gateway(gateway.url, "hosted-token").use { scenario ->
                signedIn(gateway, scenario)
                assertTrue("nothing is read before About opens", Launch.onMain(scenario) { it.about.gateway == null })
                Launch.onMain(scenario) { it.openSettings(tab = null); it.openAbout() }
                Launch.waitFor("About's gateway rows", 15_000) {
                    Launch.evaluate(scenario, { it.aboutSurface!!.view }, "document.body.innerText.indexOf('0.0.1-dev.150') >= 0 && document.body.innerText.indexOf('2026.12.20') >= 0") == "true"
                }
                assertEquals("0.0.1-dev.150", Launch.onMain(scenario) { it.about.gateway?.optString("version") })
            }
        }
    }

    @Test
    fun theLoadingBarFollowsTheLoadsMilestones() {
        // A page whose session never opens holds the cover up past the document load, so
        // the bar has to stand on the dom milestone's floor and creep from there.
        val progress = Progress(JSONObject(BundledSpec.text(assets, Progress.SPEC)))
        val domFloor = progress.floor.getValue("dom")
        FakeGateway(payloadAttribute = marker).use { gateway ->
            Launch.gateway(gateway.url, "hosted-token").use { scenario ->
                Launch.waitFor("the page to load under the cover", 30_000) { gateway.reports.isNotEmpty() }
                Launch.waitFor("the bar to stand on the document's floor", 10_000) {
                    val shown = Launch.evaluate(scenario, { it.session!!.cover.view }, "parseInt(document.getElementById('percent').textContent, 10)")
                    (shown?.toIntOrNull() ?: 0) in domFloor..99
                }
                assertEquals("dom", Launch.onMain(scenario) { it.session!!.cover.milestone })
                assertTrue(Launch.onMain(scenario) { it.session!!.cover.isUp })
            }
        }
    }

    @Test
    fun comingBackToTheFrontAsksThePageToRecheckItsSocket() {
        FakeGateway(payloadAttribute = marker, openSocket = true).use { gateway ->
            gateway.socketAnswer = FakeGateway.SocketAnswer.ACCEPT
            Launch.gateway(gateway.url, "hosted-token").use { scenario ->
                signedIn(gateway, scenario)
                Launch.evaluate(
                    scenario,
                    { it.session!!.gatewayView },
                    "window.addEventListener('online', function () { fetch('/report', { method: 'POST', body: JSON.stringify({ online: true }) }); }); true",
                )
                assertFalse(gateway.reports.any { it.has("online") })
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                Launch.waitFor("the page to hear that the app is back", 10_000) { gateway.reports.any { it.has("online") } }
                assertEquals("the document was not replaced", 1, gateway.reports.count { it.has("auth") })
                // And the rule is back where it started once the page has answered.
                val monitor: WakeMonitor = Launch.onMain(scenario) { it.wake }
                Launch.waitFor("the wake rule to settle awake", 5_000) { Launch.onMain(scenario) { monitor.state } == "awake" }
            }
        }
    }
}
