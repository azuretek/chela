package com.azuretek.claw.android

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The launcher icon on a device: the accent a hosted page publishes is read by the app's
 * own probe, chosen by the ported rule from the bundled core/spec/app-icons.json, and
 * shown by enabling that one activity alias, so the launcher lists exactly it; and a cell
 * pressed in the shared Settings picker is the stored choice the launcher then follows.
 *
 * Each test puts the launcher back as a fresh install has it, every alias in its
 * manifest state, so a run leaves no icon behind.
 */
@RunWith(AndroidJUnit4::class)
class AppIconsTest {
    private val context get() = Launch.context
    private val assets get() = context.assets
    private val marker get() = GatewayIdentity.bundled(assets).payloadAttributes.first()
    private val icons get() = AppIcons.bundled(assets)

    private fun reset() {
        context.getSharedPreferences(AppIconHost.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(GatewayStore.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        for (name in icons.iconNames) {
            context.packageManager.setComponentEnabledSetting(
                ComponentName(context.packageName, context.packageName + "." + name),
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                PackageManager.DONT_KILL_APP,
            )
        }
    }

    @Before fun before() = reset()

    @After fun after() = reset()

    /** The entries the launcher lists for this app, by alias name. */
    private fun launcherEntries(): List<String> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName)
        return context.packageManager.queryIntentActivities(intent, 0).map { it.activityInfo.name.removePrefix(context.packageName + ".") }
    }

    private fun sample(bucket: String): String {
        val samples = JSONObject(BundledSpec.text(assets, AppIcons.SPEC)).getJSONArray("samples")
        return (0 until samples.length()).map { samples.getJSONObject(it) }.first { it.getString("bucket") == bucket }.getString("accent")
    }

    @Test
    fun theLauncherListsTheIconThePagesAccentCalledFor() {
        assertEquals("a fresh install lists the default icon alone", listOf(icons.defaultIcon), launcherEntries())
        val accent = sample("h172")
        FakeGateway(payloadAttribute = marker, openSocket = true).use { gateway ->
            gateway.socketAnswer = FakeGateway.SocketAnswer.ACCEPT
            Launch.gateway(gateway.url, "icon-token").use { scenario ->
                Launch.waitFor("the session to sign in", 30_000) {
                    Launch.onMain(scenario) { a -> a.session?.state?.phase == Pairing.Phase.AUTHENTICATED && a.session?.cover?.isUp == false }
                }
                // What a Control UI theme does to its own root: an accent, and the mode it resolved.
                val painted = Launch.evaluate(
                    scenario,
                    { it.session!!.gatewayView },
                    "document.documentElement.style.setProperty('--accent', " + JsonText.quote(accent) + "); document.documentElement.setAttribute('data-theme-mode', 'light'); true",
                )
                assertEquals("true", painted)
                Launch.onMain(scenario) { a -> a.readTheme {} }
                Launch.waitFor("the probe to read the page's accent", 10_000) {
                    Launch.onMain(scenario) { a -> a.appIcons.tokens[AppIcons.ACCENT] != null }
                }
                assertEquals("light", Launch.onMain(scenario) { it.appIcons.tokens[AppIcons.SCHEME] })
                assertEquals("app_icon_h172_light", Launch.onMain(scenario) { it.appIcons.leaving() })
                assertEquals("the launcher lists the new icon, and only it", listOf("app_icon_h172_light"), launcherEntries())
                assertEquals("a second pass with nothing changed changes nothing", null, Launch.onMain(scenario) { it.appIcons.leaving() })
                assertTrue("the app is still on screen", Launch.onMain(scenario) { !it.isFinishing && it.session != null })
            }
        }
    }

    @Test
    fun aCellPressedInSettingsIsTheChoiceTheLauncherFollows() {
        FakeGateway(payloadAttribute = marker, openSocket = true).use { gateway ->
            gateway.socketAnswer = FakeGateway.SocketAnswer.ACCEPT
            Launch.gateway(gateway.url, "icon-token").use { scenario ->
                Launch.waitFor("the session to sign in", 30_000) {
                    Launch.onMain(scenario) { a -> a.session?.state?.phase == Pairing.Phase.AUTHENTICATED && a.session?.cover?.isUp == false }
                }
                Launch.onMain(scenario) { it.openSettings(tab = "behaviour") }
                val settingsJs = { script: String -> Launch.evaluate(scenario, { it.settings!!.view }, script) }
                // The picker is drawn from what this host handed over: the auto cell, then one per bucket.
                Launch.waitFor("the icon picker on the Behaviour tab", 20_000) {
                    settingsJs("(function () { var g = document.getElementById('appIcon-grid'); return !!g && g.children.length; })()") == (icons.buckets.size + 1).toString()
                }
                assertEquals("\"" + icons.auto + "\"", settingsJs("document.querySelector('#appIcon-grid [aria-checked=\"true\"]').dataset.id"))
                settingsJs("document.querySelector('#appIcon-grid [data-id=\"h292\"]').click(); true")
                Launch.waitFor("the choice to be stored", 10_000) { Launch.onMain(scenario) { it.appIcons.choice == "h292" } }
                Launch.waitFor("the page to mark the chosen cell", 10_000) {
                    settingsJs("document.querySelector('#appIcon-grid [aria-checked=\"true\"]').dataset.id") == "\"h292\""
                }
                val mode = Launch.onMain(scenario) { AppIcons.mode(it.appIcons.tokens[AppIcons.SCHEME], it.appIcons.deviceIsDark()) }
                assertEquals("app_icon_h292_$mode", Launch.onMain(scenario) { it.appIcons.leaving() })
                assertEquals(listOf("app_icon_h292_$mode"), launcherEntries())
            }
        }
    }
}
