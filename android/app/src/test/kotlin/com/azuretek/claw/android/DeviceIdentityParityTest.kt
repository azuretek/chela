package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The device identity's seed statement, against the golden cases
 * core/test/device-identity.test.js and DeviceIdentityParityTests.swift read from
 * core/fixtures/device-identity.json, and its scripts, against
 * core/spec/device-identity.json. The store behind it is the Keystore here and the
 * Keychain on the iPhone; DeviceIdentityTest proves that half on a device.
 */
class DeviceIdentityParityTest {
    private val core = File("../../core")
    private val spec = JSONObject(File(core, "spec/device-identity.json").readText())
    private val identity = DeviceIdentity(spec)
    private val fixture = JSONObject(File(core, "fixtures/device-identity.json").readText())

    @Test
    fun seedInstallationReproducesEveryFixture() {
        val cases = fixture.getJSONArray("seed")
        assertTrue("expected device-identity fixtures", cases.length() >= 3)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val input = c.getJSONObject("input")
            val value = if (input.has("identity")) input.getString("identity") else null
            assertEquals(c.getString("name"), c.getString("output"), identity.seedInstallation(value))
        }
    }

    @Test
    fun theConstantsAndScriptsComeFromTheSpec() {
        assertEquals(fixture.getString("storageKey"), identity.storageKey)
        assertEquals(fixture.getString("seedGlobal"), identity.seedGlobal)
        assertEquals(fixture.getString("messageName"), identity.messageName)
        val capture = spec.getJSONArray("capture")
        assertEquals((0 until capture.length()).joinToString("\n") { capture.getString(it) }, identity.captureScript)
        assertTrue(identity.captureScript.contains("messageHandlers." + identity.messageName))
    }

    @Test
    fun anIdentityWithQuotesAndBackslashesSurvivesTheAssignment() {
        val raw = "{\"k\":\"a\\\\b\\\"c\"}\n"
        val statement = identity.seedInstallation(raw)
        val literal = statement.substringAfter("= ").substringBefore(";\n")
        // The literal is a JSON string whose value is the identity, unchanged.
        assertEquals(raw, org.json.JSONArray("[$literal]").getString(0))
    }
}
