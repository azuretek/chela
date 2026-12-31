package com.azuretek.claw.android

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The shared Settings page on a device: a build with nothing configured is pointed at a
 * gateway from Settings alone and signs in, and a session the gateway revokes opens
 * Settings on its gateways tab, with the row saying why.
 *
 * The first test launches with no extras at all, so the path it walks is the one a
 * release build has: the debug launch seam (GatewayStore.seedFromLaunch) is never used.
 * Only the loopback cleartext exception is the debug build's, because the gateway is one
 * this test serves itself.
 */
@RunWith(AndroidJUnit4::class)
class SettingsTest {
    private val assets get() = Launch.context.assets
    private val marker get() = GatewayIdentity.bundled(assets).payloadAttributes.first()

    private fun clearStoredList() {
        Launch.context.getSharedPreferences(GatewayStore.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Before fun before() = clearStoredList()

    @After fun after() = clearStoredList()

    private fun settingsJs(scenario: ActivityScenario<MainActivity>, script: String): String? =
        Launch.evaluate(scenario, { it.settings!!.view }, script)

    @Test
    fun aBuildWithNothingConfiguredIsPointedAtAGatewayFromSettingsAndSignsIn() {
        // The surface this client is handed: the gateways and behaviour tabs and the push row's
        // notifications tab are Android's, the rest is absent.
        val surface = JSONObject(BundledSpec.text(assets, "spec/settings.json"))
        val tabs = surface.getJSONArray("tabs")
        val mine = (0 until tabs.length()).map { tabs.getJSONObject(it) }
            .filter { t -> t.getJSONArray("clients").let { c -> (0 until c.length()).any { c.getString(it) == SettingsHost.CLIENT } } }
            .map { it.getString("id") }
        assertEquals(listOf("gateways", "behaviour", "notifications"), mine)
        FakeGateway(payloadAttribute = marker, openSocket = true).use { gateway ->
            gateway.socketAnswer = FakeGateway.SocketAnswer.ACCEPT
            ActivityScenario.launch<MainActivity>(Intent(Launch.context, MainActivity::class.java)).use { scenario ->
                // Settings is the whole screen, because there is nothing behind it.
                Launch.waitFor("the shared Settings page to be the app, with its add form", 30_000) {
                    Launch.onMain(scenario) { it.session == null && it.settings?.asPage == true } &&
                        settingsJs(scenario, "!!document.getElementById('new-url') && document.body.classList.contains('as-page')") == "true"
                }
                // Only this client's tabs are drawn: the page reads the split it was handed.
                assertEquals("\"gateways,behaviour,notifications\"", settingsJs(scenario, "Array.prototype.filter.call(document.querySelectorAll('#tabs .tab'), function (t) { return !t.hidden; }).map(function (t) { return t.id.replace('tab-', ''); }).join(',')"))
                // The push row says what the push path knows, composed by this host (PushStatus).
                val label = JsonText.quote(Push.status(Launch.context, null, null).label)
                Launch.waitFor("the push row to read " + label, 10_000) {
                    settingsJs(scenario, "(document.getElementById('pushStatus-badge') || {}).textContent") == label
                }
                val typed = settingsJs(
                    scenario,
                    """
                    (function () {
                      function set(id, value) {
                        var field = document.getElementById(id);
                        field.value = value;
                        field.dispatchEvent(new Event('input', { bubbles: true }));
                      }
                      set('new-label', 'Loopback');
                      set('new-url', ${JsonText.quote(gateway.url)});
                      set('new-token', 'settings-token');
                      document.getElementById('add').click();
                      return true;
                    })()
                    """.trimIndent(),
                )
                assertEquals("true", typed)
                // One press keeps the address and the token, against the id the host assigned.
                Launch.waitFor("the gateway and its token to be stored", 15_000) {
                    Launch.onMain(scenario) { a -> a.store.gateways.size == 1 && a.store.hasCredential(a.store.gateways[0].id, "token") }
                }
                val added = Launch.onMain(scenario) { it.store.gateways[0] }
                assertEquals("Loopback", added.label)
                assertEquals(gateway.url, added.url)
                assertTrue("adding is not connecting", Launch.onMain(scenario) { it.session == null })
                Launch.waitFor("the row's Connect", 10_000) {
                    settingsJs(scenario, "Array.prototype.some.call(document.querySelectorAll('button'), function (b) { return b.textContent === 'Connect'; })") == "true"
                }
                settingsJs(scenario, "Array.prototype.find.call(document.querySelectorAll('button'), function (b) { return b.textContent === 'Connect'; }).click(); true")

                // The page is the surface, signed in with the token typed into Settings.
                Launch.waitFor("the gateway page to report the token it booted with", 30_000) { gateway.reports.isNotEmpty() }
                assertEquals("settings-token", gateway.reports.first().getJSONObject("auth").getString("token"))
                Launch.waitFor("the session to sign in and the cover to come down", 30_000) {
                    Launch.onMain(scenario) { a ->
                        val s = a.session
                        s != null && s.state.phase == Pairing.Phase.AUTHENTICATED && !s.cover.isUp && a.settings == null
                    }
                }
                assertEquals(Connection.Phase.CONNECTED, Launch.onMain(scenario) { it.connectionState.phase })
                for (line in gateway.requests) assertFalse("a request carried the token: " + line, line.contains("settings-token"))
            }
            // It was stored, not held for the run: a fresh read of the store finds it active.
            val stored = GatewayStore(Launch.context)
            assertEquals(gateway.url, stored.activeGateway?.url)
            assertTrue(stored.holdsCredential(stored.activeGateway!!))
            stored.remove(stored.activeGateway!!.id)
        }
    }

    @Test
    fun aPastedPairingCodeAddsItsGatewayAndHandsThePageTheTokenOnce() {
        // A pairing code as the gateway writes one (core/spec/pairing-code.json): base64url of
        // its JSON, pointing at the gateway this test serves. The token is made up.
        val token = "Fake0SetupToken0For0AndroidTests"
        FakeGateway(payloadAttribute = marker, openSocket = true).use { gateway ->
            gateway.socketAnswer = FakeGateway.SocketAnswer.ACCEPT
            val payload = JsonText.obj(
                listOf(
                    "url" to JsonText.quote(gateway.url.replaceFirst("http://", "ws://")),
                    "bootstrapToken" to JsonText.quote(token),
                    "expiresAtMs" to (System.currentTimeMillis() + 600_000).toString(),
                ),
            )
            val code = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(payload.toByteArray(Charsets.UTF_8))
            ActivityScenario.launch<MainActivity>(Intent(Launch.context, MainActivity::class.java)).use { scenario ->
                Launch.waitFor("the shared Settings page to offer pairing with a code", 30_000) {
                    settingsJs(scenario, "!!document.getElementById('pair-code') && !!document.getElementById('pair')") == "true"
                }
                // The group speaks the spec's words, which this client reads through PairingCode.
                val words = PairingCode.bundled(assets).copy
                assertEquals(JsonText.quote(words.getString("pair")), settingsJs(scenario, "document.getElementById('pair').textContent"))
                // The camera is the iPhone's; this client takes the pasted code, so there is no Scan.
                assertEquals("false", settingsJs(scenario, "!!document.getElementById('scan-code')"))
                settingsJs(
                    scenario,
                    "document.getElementById('pair-code').value = " + JsonText.quote(code) + "; document.getElementById('pair').click(); true",
                )
                Launch.waitFor("the gateway page to boot", 30_000) { gateway.reports.isNotEmpty() }
                val href = gateway.reports.first().getString("href")
                val fragment = href.substringAfter('#', "").split('&')
                assertTrue("the token rode the first load's fragment: " + href.substringBefore('#'), fragment.contains("bootstrapToken=" + token))
                assertFalse("no gateway token rode along", fragment.any { it.startsWith("token=") })
                val added = Launch.onMain(scenario) { it.store.gateways.single() }
                assertTrue(SettingsHost.sameAddress(added.url, gateway.url))
                Launch.onMain(scenario) { a ->
                    assertTrue("a code-paired gateway is one the Control UI is shown for", a.store.holdsCredential(added))
                    assertFalse("no token is stored for it", a.store.hasCredential(added.id, "token"))
                    assertFalse("the token was taken by that one load", a.store.hasPairingToken(added.id))
                }
                for (line in gateway.requests) assertFalse("a request carried the code's token: " + line, line.contains(token))
            }
            val stored = GatewayStore(Launch.context)
            stored.activeGateway?.let { stored.remove(it.id) }
        }
    }

    @Test
    fun aRevokedSessionOpensSettingsOnTheGatewaysTab() {
        val pairing = Pairing(JSONObject(BundledSpec.text(assets, "spec/pairing.json")))
        val connection = Connection(JSONObject(BundledSpec.text(assets, "spec/connection.json")))
        FakeGateway(payloadAttribute = marker, openSocket = true).use { gateway ->
            gateway.socketAnswer = FakeGateway.SocketAnswer.ACCEPT
            Launch.gateway(gateway.url, "revoked-token").use { scenario ->
                Launch.waitFor("the session to sign in", 30_000) {
                    Launch.onMain(scenario) { a -> a.session?.state?.phase == Pairing.Phase.AUTHENTICATED && a.session?.cover?.isUp == false }
                }
                assertTrue("nothing opened Settings while signed in", Launch.onMain(scenario) { it.settings == null })

                gateway.revoke()

                Launch.waitFor("Settings over the page, on the gateways tab", 20_000) {
                    Launch.onMain(scenario) { a -> a.settings?.tab == pairing.routeSettingsTab && a.settings?.asPage == false } &&
                        settingsJs(scenario, "document.getElementById('tab-gateways').getAttribute('aria-selected') === 'true' && !document.getElementById('panel-gateways').hidden") == "true"
                }
                assertTrue(Launch.onMain(scenario) { it.session!!.state.isPairing })
                // The row says why, in the spec's words, rather than Connected or Connecting.
                Launch.waitFor("the gateway's row to say it needs approval", 10_000) {
                    settingsJs(scenario, "Array.prototype.map.call(document.querySelectorAll('.badge'), function (b) { return b.textContent; }).join('|')")
                        ?.contains(connection.pendingLabel) == true
                }
                assertEquals(Connection.Phase.PENDING, Launch.onMain(scenario) { it.connectionState.phase })
            }
        }
    }
}
