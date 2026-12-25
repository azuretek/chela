package com.azuretek.claw.android

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Control UI's OWN connection screen is never the surface, on a device.
 *
 * The Android half of LoginGateConnectUITests.swift. A gateway served from inside the
 * test draws the upstream login gate, built from the selectors in
 * core/spec/login-gate-connect.json (the file the app bundles), the way the Control UI
 * draws it when its socket is refused. The app must keep its own loading cover over the
 * page, land on that cover's failed state with Try again inside the gate hold rather
 * than on the load's longer deadline, and on Try again cover the page again rather than
 * show it.
 */
@RunWith(AndroidJUnit4::class)
class LoginGateConnectTest {
    private fun gate(): LoginGateConnect = LoginGateConnect(org.json.JSONObject(BundledSpec.text(Launch.context.assets, "spec/login-gate-connect.json")))

    private fun gateMarkup(gate: LoginGateConnect): String {
        val s = gate.selectors
        val cls = { key: String -> s.getValue(key).removePrefix(".") }
        return "<" + s.getValue("gate") + "><div class=\"" + cls("failure") + "\"><span class=\"" + cls("failureTitle") +
            "\">Gateway unreachable</span></div><button class=\"" + cls("connect") + "\">Connect</button></" + s.getValue("gate") + ">"
    }

    private fun server(gate: LoginGateConnect) = FakeGateway(
        payloadAttribute = GatewayIdentity.bundled(Launch.context.assets).payloadAttributes.first(),
        gateMarkup = gateMarkup(gate),
    )

    @Test
    fun thePagesOwnConnectionScreenIsNeverTheSurface() {
        val gate = gate()
        server(gate).use { gateway ->
            val started = SystemClock.uptimeMillis()
            Launch.gateway(gateway.url, "login-gate-test").use { scenario ->
                Launch.waitFor("the page to load and report, so the gate was really reached", 30_000) { gateway.reports.isNotEmpty() }
                // From the moment the page is there until the cover fails, the cover is over it.
                Launch.waitFor("the cover's failed state", 30_000) {
                    val (up, failed) = Launch.onMain(scenario) { it.session!!.cover.isUp to it.session!!.cover.failed }
                    assertTrue("the Control UI's own connection screen was on screen with nothing over it", up)
                    failed
                }
                val elapsed = SystemClock.uptimeMillis() - started
                assertTrue(
                    "the cover failed after " + elapsed + " ms, which is the load deadline and not the gate hold: the gate was not read",
                    elapsed < gate.deadlineMs,
                )
                Launch.waitFor("Try again on the cover", 10_000) {
                    Launch.evaluate(scenario, { it.session!!.cover.view }, "!document.getElementById('retry').hidden") == "true"
                }
                assertTrue(Launch.onMain(scenario) { it.session!!.cover.isUp })
            }
        }
    }

    @Test
    fun tryAgainFromTheFailedStateCoversRatherThanShowingThePage() {
        val gate = gate()
        server(gate).use { gateway ->
            Launch.gateway(gateway.url, "login-gate-test").use { scenario ->
                Launch.waitFor("the cover's failed state", 30_000) { Launch.onMain(scenario) { it.session!!.cover.failed } }
                val served = gateway.requests.count { it.startsWith("GET / ") }
                Launch.evaluate(scenario, { it.session!!.cover.view }, "document.getElementById('retry').click(); true")
                Launch.waitFor("Try again to start a new attempt", 10_000) { gateway.requests.count { it.startsWith("GET / ") } > served }
                assertTrue("Try again goes through the loading screen", Launch.onMain(scenario) { it.session!!.cover.isUp })
                Launch.waitFor("the gate to fail the cover again", 30_000) { Launch.onMain(scenario) { it.session!!.cover.failed } }
            }
        }
    }
}
