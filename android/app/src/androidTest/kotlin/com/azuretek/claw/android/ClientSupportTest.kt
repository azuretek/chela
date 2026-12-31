package com.azuretek.claw.android

import android.content.Context
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The update prompt on a device: a gateway page that publishes an identity whose entry
 * for this app needs a newer build raises the prompt on the shared bar, through the
 * page script, the transport and the activity's real raiser; and a publish with no
 * entry, which is what an older gateway's page amounts to, takes it down.
 *
 * The page stands in for the Control UI the way core/test/client-support.test.js and
 * the desktop's scripts/test-client-support.mjs do: it defines
 * __NUCLEO_GATEWAY_IDENTITY__ and dispatches nucleo:gateway-identity, which is what
 * publishGatewayIdentity in the gateway's ui/src/lib/product-identity.ts does on every
 * hello. The words come from core/spec/client-support.json, read through the loader the
 * app uses.
 */
@RunWith(AndroidJUnit4::class)
class ClientSupportTest {
    private val assets get() = Launch.context.assets
    private val spec get() = JSONObject(BundledSpec.text(assets, "spec/client-support.json"))

    @Before fun before() {
        Launch.context.getSharedPreferences(GatewayStore.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After fun after() = before()

    private fun publish(entry: String) =
        "(function () { Object.defineProperty(window, '__NUCLEO_GATEWAY_IDENTITY__', { value: Object.freeze({ product: 'Núcleo', gateway: { version: '0.0.1-dev.999' }, webApp: {}, client: " +
            entry + " }), configurable: true }); window.dispatchEvent(new Event('nucleo:gateway-identity')); return true; })()"

    private val needsNewer =
        "{ id: 'nucleo-android', minVersion: '999.0.0', capabilities: ['gateway-identity'], installUrl: 'https://nucleo.azuretek.com/clients', releasesUrl: 'https://github.com/azuretek/nucleo-client/releases' }"

    private fun bannerJs(scenario: ActivityScenario<MainActivity>, script: String): String? {
        if (Launch.onMain(scenario) { it.noticeLayer.bannerPage == null }) return null
        return Launch.evaluate(scenario, { it.noticeLayer.bannerPage!!.view }, script)
    }

    @Test
    fun aGatewayThatNeedsANewerBuildRaisesThePromptAndOneWithNoEntryTakesItDown() {
        val id = spec.getJSONObject("notice").getString("id")
        val words = spec.getJSONObject("notice")
        FakeGateway(
            payloadAttribute = GatewayIdentity.bundled(assets).payloadAttributes.first(),
            probe = publish(needsNewer),
            body = "<main>gateway</main>",
        ).use { gateway ->
            Launch.gateway(gateway.url, "client-support-token").use { scenario ->
                Launch.waitFor("the page to publish", 30_000) { gateway.reports.any { it.has("probe") } }
                Launch.waitFor("the prompt on the bar", 30_000) {
                    bannerJs(scenario, "!!document.getElementById('n-$id')") == "true"
                }
                val message = bannerJs(scenario, "document.querySelector('#n-$id .banner__message').textContent")
                assertEquals(JsonText.quote(words.getString("message").replace("{app}", "Núcleo app")), message)
                val detail = bannerJs(scenario, "document.querySelector('#n-$id .banner__detail').textContent") ?: ""
                assertTrue(detail, detail.contains("999.0.0"))
                assertEquals(JsonText.quote(words.getString("actionLabel")), bannerJs(scenario, "document.querySelector('#n-$id .banner__action').textContent"))

                assertEquals("true", Launch.evaluate(scenario, { it.session!!.gatewayView }, publish("null")))
                Launch.waitFor("the prompt to come down", 15_000) { Launch.onMain(scenario) { it.notices.get(id) == null } }
            }
        }
    }
}
