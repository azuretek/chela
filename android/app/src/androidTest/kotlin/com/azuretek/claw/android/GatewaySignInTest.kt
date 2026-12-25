package com.azuretek.claw.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Signing in, on a device: the stored token reaches the page on the native global and
 * never on the address, and a device the gateway has not approved shows the pairing
 * screen with the exact command and clears it on its own once the approval lands.
 *
 * The values these assert come from the specs the app bundles,
 * core/spec/native-control-auth.json and core/spec/pairing.json, read through the same
 * loader the app uses.
 */
@RunWith(AndroidJUnit4::class)
class GatewaySignInTest {
    private val assets get() = Launch.context.assets
    private val marker get() = GatewayIdentity.bundled(assets).payloadAttributes.first()

    @Test
    fun theStoredTokenReachesThePageOnTheNativeGlobalAndNeverTheAddress() {
        val auth = NativeControlAuth(JSONObject(BundledSpec.text(assets, "spec/native-control-auth.json")))
        FakeGateway(payloadAttribute = marker).use { gateway ->
            Launch.gateway(gateway.url, "instrumented-token").use {
                Launch.waitFor("the page to report what it booted with", 30_000) { gateway.reports.isNotEmpty() }
                val seen = gateway.reports.first().getJSONObject("auth")
                // Both sides keep their keys in insertion order on a device, so the serialized forms compare.
                assertEquals("the object the page read from " + auth.global + " at boot", JSONObject(auth.objectJson("instrumented-token")).toString(), seen.toString())
                assertEquals("openclaw-android", seen.getJSONObject("client").getString("id"))
                for (line in gateway.requests) assertFalse("a request carried the token: " + line, line.contains("instrumented-token"))
                assertFalse(gateway.reports.first().getString("href").contains("token"))
            }
        }
    }

    @Test
    fun aDeviceWaitingForApprovalShowsTheCommandAndClearsOnItsOwn() {
        val pairing = Pairing(JSONObject(BundledSpec.text(assets, "spec/pairing.json")))
        FakeGateway(payloadAttribute = marker, openSocket = true).use { gateway ->
            gateway.socketAnswer = FakeGateway.SocketAnswer.REFUSE_PAIRING
            Launch.gateway(gateway.url, "instrumented-token").use { scenario ->
                Launch.waitFor("the pairing screen with the exact approve command", 30_000) {
                    Launch.onMain(scenario) { it.session!!.pairingScreen.view.isShown && it.session!!.pairingScreen.shownCommand == pairing.approveCommand("req-instrumented-1") }
                }
                // Several retry beats while waiting, and the screen holds through them.
                val refused = gateway.sockets
                Launch.waitFor("the reconnect cadence to try again under the screen", 3 * pairing.retryMillis + 10_000) { gateway.sockets > refused }
                assertTrue(Launch.onMain(scenario) { it.session!!.pairingScreen.view.isShown })
                // The operator approves: the next attempt's socket stays open.
                gateway.socketAnswer = FakeGateway.SocketAnswer.ACCEPT
                Launch.waitFor("the screen to clear on its own and the page to be the surface", pairing.retryMillis + 20_000) {
                    Launch.onMain(scenario) { s ->
                        val session = s.session!!
                        session.state.phase == Pairing.Phase.AUTHENTICATED && !session.pairingScreen.view.isShown && !session.cover.isUp
                    }
                }
            }
        }
    }
}
