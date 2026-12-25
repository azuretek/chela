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
 * gateway refuses, the published frame moves with the app's chrome, the page's own App
 * settings control opens Settings, and coming back to the front asks the page to recheck
 * its socket.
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
    private val affordance get() = AppSettingsAffordance(JSONObject(BundledSpec.text(assets, AppSettingsAffordance.SPEC)), "Chela")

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
                // And its own way out goes back to the page.
                Launch.waitFor("the page's close control", 10_000) {
                    Launch.evaluate(scenario, { it.settings!!.view }, "!!document.getElementById('close') && !document.getElementById('close').hidden") == "true"
                }
                Launch.evaluate(scenario, { it.settings!!.view }, "document.getElementById('close').click(); true")
                Launch.waitFor("Settings to close onto the page", 10_000) { Launch.onMain(scenario) { it.settings == null } }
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
