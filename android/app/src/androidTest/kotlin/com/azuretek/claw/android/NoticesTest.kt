package com.azuretek.claw.android

import android.content.Context
import android.content.Intent
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.net.InetAddress
import java.net.ServerSocket
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Notices on a device, drawn by the desktop's own banner and sweep pages: a gateway that
 * cannot be reached raises the connection notice, whose action opens Settings; the X
 * reads a card and the sweep reads them all; and a build that keeps failing to start
 * says so on the bar.
 *
 * The words come from the specs the app bundles, core/spec/banner.json and
 * core/spec/bootstrap-health.json, read through the same loader the app uses.
 */
@RunWith(AndroidJUnit4::class)
class NoticesTest {
    private val assets get() = Launch.context.assets
    private val bannerSpec get() = JSONObject(BundledSpec.text(assets, "spec/banner.json"))

    private fun bootPrefs() = Launch.context.getSharedPreferences("chela.boot", Context.MODE_PRIVATE)

    @Before fun before() {
        bootPrefs().edit().clear().commit()
        Launch.context.getSharedPreferences(GatewayStore.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After fun after() = before()

    /** Run [script] in the bar's page; null while there is no bar. */
    private fun bannerJs(scenario: ActivityScenario<MainActivity>, script: String): String? {
        if (Launch.onMain(scenario) { it.noticeLayer.bannerPage == null }) return null
        return Launch.evaluate(scenario, { it.noticeLayer.bannerPage!!.view }, script)
    }

    /** An address on the loopback with nothing listening, so the probe is refused. */
    private fun nobodyHome(): String {
        val socket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port = socket.localPort
        socket.close()
        return "http://127.0.0.1:$port/"
    }

    @Test
    fun aGatewayThatCannotBeReachedRaisesTheConnectionNoticeWhoseActionOpensSettings() {
        Launch.gateway(nobodyHome(), "notices-token").use { scenario ->
            Launch.waitFor("the connection notice on the bar", 30_000) {
                bannerJs(scenario, "!!document.getElementById('n-connection')") == "true"
            }
            val message = bannerJs(scenario, "document.querySelector('#n-connection .banner__message').textContent")
            assertEquals("\"Cannot connect to 127.0.0.1\"", message)
            assertEquals("\"Open Settings\"", bannerJs(scenario, "document.querySelector('#n-connection .banner__action').textContent"))
            // Styled by the token sheet the desktop inserts into the same page (core/spec/tokens.json).
            val tokens = JSONObject(BundledSpec.text(assets, "spec/tokens.json"))
            assertEquals(
                "the card radius from the token spec",
                JsonText.quote(tokens.getJSONObject("card").getString("radius")),
                bannerJs(scenario, "getComputedStyle(document.documentElement).getPropertyValue('--notice-radius').trim()"),
            )
            // The bar's view is the card cluster and no bigger, at the top.
            Launch.waitFor("the bar's view to take the cards' size", 10_000) {
                Launch.onMain(scenario) { a -> a.noticeLayer.bannerSize.second > 0 && a.noticeLayer.bannerPage!!.view.height < a.window.decorView.height / 2 }
            }

            bannerJs(scenario, "document.querySelector('#n-connection .banner__action').click(); true")
            Launch.waitFor("Settings over the page", 10_000) { Launch.onMain(scenario) { it.settings != null } }
            assertTrue("the bar stays over Settings", Launch.onMain(scenario) { a ->
                val bar = a.noticeLayer.bannerPage!!.view
                val root = bar.parent as android.view.ViewGroup
                root.indexOfChild(bar) > root.indexOfChild(a.settings!!.view)
            })

            // The X reads the card rather than clearing it: the condition is still true.
            val read = bannerSpec.getJSONObject("dismiss").getJSONObject("read")
            assertEquals(JsonText.quote(read.getString("label")), bannerJs(scenario, "document.querySelector('#n-connection .banner__close').getAttribute('aria-label')"))
            bannerJs(scenario, "document.querySelector('#n-connection .banner__close').click(); true")
            Launch.waitFor("the bar to come down with its last unread card", 10_000) {
                Launch.onMain(scenario) { it.noticeLayer.bannerPage == null && it.noticeLayer.sweepPage == null }
            }
            Launch.onMain(scenario) { a ->
                assertTrue("still listed", a.notices.get(MainActivity.NOTICE_CONNECTION) != null)
                assertTrue("and read", a.notices.get(MainActivity.NOTICE_CONNECTION)!!.read)
            }
        }
    }

    @Test
    fun theSweepReadsEveryCardTheOnesThatRefuseTheXIncluded() {
        ActivityScenario.launch<MainActivity>(Intent(Launch.context, MainActivity::class.java)).use { scenario ->
            Launch.waitFor("Settings to be the app", 30_000) { Launch.onMain(scenario) { it.settings != null } }
            Launch.onMain(scenario) { a ->
                a.notices.set("one", "First condition", tone = "warn")
                a.notices.set("two", "Second condition", tone = "info", dismissible = false)
            }
            Launch.waitFor("both cards and the sweep", 15_000) {
                bannerJs(scenario, "!!document.getElementById('n-one') && !!document.getElementById('n-two')") == "true" &&
                    Launch.onMain(scenario) { it.noticeLayer.sweepPage?.view?.visibility == View.VISIBLE }
            }
            assertEquals("a card that refuses the X has none", "true", bannerJs(scenario, "!document.querySelector('#n-two .banner__close')"))
            val label = bannerSpec.getJSONObject("sweep").getString("label")
            Launch.waitFor("the sweep to carry the spec's words", 10_000) {
                Launch.evaluate(scenario, { it.noticeLayer.sweepPage!!.view }, "document.getElementById('sweep').textContent") == JsonText.quote(label)
            }
            Launch.evaluate(scenario, { it.noticeLayer.sweepPage!!.view }, "document.getElementById('sweep').click(); true")
            Launch.waitFor("the bar to come down and the sweep with it", 10_000) {
                Launch.onMain(scenario) { a -> a.notices.unread().isEmpty() && a.noticeLayer.bannerPage == null && a.noticeLayer.sweepPage == null }
            }
            assertEquals("nothing is cleared, only read", 2, Launch.onMain(scenario) { it.notices.size })
        }
    }

    @Test
    fun aBuildThatKeepsFailingToStartSaysSoOnTheBar() {
        val health = BootstrapHealth(JSONObject(BundledSpec.text(assets, "spec/bootstrap-health.json")))
        val version = Launch.context.packageManager.getPackageInfo(Launch.context.packageName, 0).versionName
        // Three boots of this build that never finished, as a crash loop leaves them.
        var marker: BootstrapHealth.Marker? = null
        repeat(health.defaultThreshold) { marker = health.beginAttempt(marker, version, "window-create") }
        bootPrefs().edit().putString("marker", marker!!.toJson().toString()).commit()

        ActivityScenario.launch<MainActivity>(Intent(Launch.context, MainActivity::class.java)).use { scenario ->
            Launch.waitFor("the broken-build notice on the bar", 30_000) {
                bannerJs(scenario, "!!document.getElementById('n-" + MainActivity.NOTICE_BOOTSTRAP + "')") == "true"
            }
            val detail = bannerJs(scenario, "document.querySelector('#n-bootstrap .banner__detail').textContent") ?: ""
            assertTrue(detail, detail.contains(health.defaultThreshold.toString() + " times in a row"))
            assertTrue("Android offers no rollback it cannot do", detail.contains("reinstall from the release page"))
            // This boot finished, so the next launch has nothing to count.
            Launch.waitFor("this boot's marker to be cleared once a page loaded", 15_000) { bootPrefs().getString("marker", null) == null }
        }
        ActivityScenario.launch<MainActivity>(Intent(Launch.context, MainActivity::class.java)).use { scenario ->
            Launch.waitFor("Settings to load", 30_000) { Launch.onMain(scenario) { it.settings != null } }
            assertNull("a clean boot raises nothing", Launch.onMain(scenario) { it.notices.get(MainActivity.NOTICE_BOOTSTRAP) })
            assertFalse(Launch.onMain(scenario) { it.notices.unread().any { n -> n.id == MainActivity.NOTICE_BOOTSTRAP } })
        }
    }
}
