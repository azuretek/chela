package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The injected App settings control against core/spec/app-settings-affordance.json, the
 * file core/test/app-settings-affordance.test.js and AppSettingsAffordanceParityTests.swift
 * read: the script is that file's one copy, and the bridge is this client's.
 */
class AppSettingsAffordanceParityTest {
    private val spec = JSONObject(File("../../core", "spec/app-settings-affordance.json").readText())
    private val affordance = AppSettingsAffordance(spec, "Núcleo")

    @Test
    fun theInstalledScriptIsTheFileTheDesktopReads() {
        val lines = spec.getJSONArray("script")
        val expected = (0 until lines.length()).joinToString("\n") { lines.getString(it) }
        assertFalse(expected.isEmpty())
        assertEquals(expected, affordance.script)
        assertEquals(spec.getString("global"), affordance.global)
        assertEquals(spec.getString("configGlobal"), affordance.configGlobal)
        assertEquals(spec.getString("marker"), affordance.marker)
    }

    @Test
    fun theInstallationIsTheBridgeThenTheConfigThenTheScript() {
        val installation = affordance.installation()
        val bridge = installation.indexOf("window." + affordance.global + " = {")
        val config = installation.indexOf("window." + affordance.configGlobal + " = {")
        assertTrue("the bridge global is set", bridge >= 0)
        assertTrue("the config global is set after it", config > bridge)
        assertTrue("the shared script is installed verbatim, last", installation.endsWith(affordance.script))
        assertTrue("the label is carried", installation.contains("\"label\":\"App settings\""))
        assertTrue("the tooltip names this product", installation.contains("\"tooltip\":\"Núcleo settings\""))
        assertTrue("the bridge posts to its handler", installation.contains("window.webkit.messageHandlers." + AppSettingsAffordance.MESSAGE_NAME + ".postMessage"))
        val anchors = spec.getJSONObject("anchors")
        for (key in anchors.keys()) assertTrue("the anchor $key is handed over", installation.contains(JsonText.quote(anchors.getString(key))))
    }

    @Test
    fun theBridgePostsOnAHandlerTheTransportDefines() {
        // The handler exists on Android only because GatewayTransport defines it over the
        // door, so the session must name it in the prelude it installs.
        val session = File("src/main/kotlin/com/azuretek/claw/android/GatewaySession.kt").readText()
        assertTrue(session.contains("AppSettingsAffordance.MESSAGE_NAME)),"))
        assertTrue(GatewayTransport.prelude(listOf(AppSettingsAffordance.MESSAGE_NAME)).contains(JsonText.quote(AppSettingsAffordance.MESSAGE_NAME)))
        assertTrue("a press of the control reaches the shell", session.contains("AppSettingsAffordance.MESSAGE_NAME -> hooks.openAppSettings()"))
    }

    @Test
    fun theReadinessQuestionAsksAboutTheSpecsOwnSurfaceAndRoute() {
        val source = affordance.controlUiSettingsReadySource()
        assertNotNull("this build cannot ask whether the destination arrived", source)
        assertTrue(source!!.contains(JsonText.quote(spec.getJSONObject("anchors").getString("controlUiSettingsSurface"))))
        assertTrue(source.contains(JsonText.quote(spec.getJSONObject("routes").getString("appearance"))))
        assertTrue("the route half", source.contains("location.pathname"))
        assertTrue("the painted half", source.contains("getBoundingClientRect"))
        assertTrue(affordance.controlUiSettingsSource().contains("openControlUiSettings()"))
    }

    @Test
    fun theHandoffTimingIsTheSpecsSoEveryClientHoldsTheSameLine() {
        val handoff = spec.getJSONObject("handoff")
        assertEquals(handoff.getLong("readyTimeoutMs"), affordance.readyTimeoutMs)
        assertEquals(handoff.getLong("pollMs"), affordance.pollMs)
        assertTrue(affordance.readyTimeoutMs > affordance.pollMs)
    }
}
