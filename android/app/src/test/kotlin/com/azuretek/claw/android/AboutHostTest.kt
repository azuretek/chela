package com.azuretek.claw.android

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * About's gateway rows, as this client answers them: the cases the iPhone's AboutHostTests
 * asserts. About names the gateway in front of the reader, read live off its page with the
 * shared read in core/spec/client-identity.json, and never a bundled pin: the pin in
 * core/spec/upstream-reference.json names the revision our borrowed CSS came from, not the
 * gateway anyone is connected to.
 */
class AboutHostTest {
    private val core = File("../../core")
    private val identity = JSONObject(File(core, "spec/client-identity.json").readText())

    /** What the Android build copies into the APK, read from the file that decides it. */
    private fun shipped(): Set<String> {
        val gradle = File("build.gradle.kts").readText()
        val block = Regex("val androidSpecs = listOf\\(([\\s\\S]*?)\\n\\)").find(gradle)?.groupValues?.get(1)
        assertNotNull("build.gradle.kts declares no androidSpecs, so this test would hold nothing", block)
        return Regex("\"([a-z0-9-]+\\.json)\"").findAll(block!!).map { it.groupValues[1] }.toSet()
    }

    @Test
    fun theApkCarriesNoPinForAboutToFallBackOn() {
        val pin = File(core, "spec/upstream-reference.json")
        assertTrue("the pin is gone from core/spec, so this test proves nothing", pin.exists())
        val specs = shipped()
        assertTrue("the copy list was read", specs.contains("client-identity.json"))
        assertFalse("core/spec/upstream-reference.json is bundled, so About could name a static revision", specs.contains(pin.name))
        // The copy task takes every fixture but only the named specs, so nothing else
        // can carry the pin into the APK.
        assertTrue(File("build.gradle.kts").readText().contains("from(rootProject.file(\"../core/spec/\$name\"))"))
    }

    @Test
    fun theApkCarriesNoGatewayReleasePin() {
        // The Núcleo release the release train last verified this client against is
        // release metadata: About names the live gateway, so the pin must not ship.
        val pin = File(core, "spec/gateway-release.json")
        assertTrue("the release pin is gone from core/spec, so this test proves nothing", pin.exists())
        val specs = shipped()
        assertTrue("the copy list was read", specs.contains("client-identity.json"))
        assertFalse("core/spec/gateway-release.json is bundled, so About could name the verified release instead of the live gateway", specs.contains(pin.name))
    }

    @Test
    fun theStateNamesNoGatewayBeforeOneIsRead() {
        val state = AboutHost.state("0.0.1", "No check yet this run.", JSONArray(), null, null)
        assertTrue("the About state named a gateway nobody read", state.isNull("gateway"))
        val read = ClientIdentity.parseGateway("{\"product\":\"Nucleo\",\"version\":\"0.0.1-dev.150\",\"commit\":\"9be44ce0d5\",\"openclawVersion\":\"2026.12.20\"}")
        val named = AboutHost.state("0.0.1", "", JSONArray(), read, null).getJSONObject("gateway")
        assertEquals("0.0.1-dev.150", named.getString("version"))
        assertEquals("9be44ce0d5", named.getString("commit"))
    }

    @Test
    fun theStateCarriesTheKeysThePageDraws() {
        val updates = UpdatePolicy(JSONObject(File(core, "spec/updates.json").readText()))
        val facts = JSONArray().put(JSONObject().put("label", "Version").put("value", "0.0.1"))
        val state = AboutHost.state("0.0.1", "", facts, null, updates.forThisBuild(release = true))
        for (key in listOf("build", "updateStatus", "updateReady", "canInstall", "autoUpdate", "facts", "gateway")) {
            assertTrue("the About state is missing $key, which the page reads", state.has(key))
        }
        assertTrue(state.getBoolean("canInstall"))
        assertTrue(state.getBoolean("autoUpdate"))
        val off = AboutHost.state("0.0.1", "", facts, null, updates.forThisBuild(release = true, autoUpdate = false))
        assertFalse(off.getBoolean("autoUpdate"))
    }

    @Test
    fun theLiveReadIsTheSharedScript() {
        val lines = identity.getJSONArray("gatewayRead")
        val read = ClientIdentity.gatewayRead(identity)
        assertEquals((0 until lines.length()).joinToString("\n") { lines.getString(it) }, read)
        assertTrue(read.contains(identity.getString("gatewayGlobal")))
        // evaluateJavascript hands the read's string back as a JSON literal.
        val answer = "{\"product\":\"Nucleo\",\"version\":\"0.0.1-dev.150\",\"commit\":null,\"openclawVersion\":\"2026.12.20\"}"
        val parsed = ClientIdentity.parseGateway(ClientIdentity.evaluated(JsonText.quote(answer)))
        assertEquals("0.0.1-dev.150", parsed!!.getString("version"))
        assertTrue(parsed.isNull("commit"))
        assertNull(ClientIdentity.parseGateway("null"))
        assertNull(ClientIdentity.parseGateway(ClientIdentity.evaluated("\"null\"")))
        assertNull("an identity naming no version is none", ClientIdentity.parseGateway("{\"product\":\"Nucleo\"}"))
        assertNull(ClientIdentity.parseGateway("not json"))
    }
}
