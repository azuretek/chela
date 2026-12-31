package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pairing code reader, against the golden cases core/test/pairing-code.test.js and
 * PairingCodeParityTests.swift read from core/fixtures/pairing-code.json, with the reader
 * built from the repository's own core/spec/pairing-code.json.
 */
class PairingCodeParityTest {
    private val core = File("../../core")
    private val reader = PairingCode(JSONObject(File(core, "spec/pairing-code.json").readText()))

    @Test
    fun readReproducesEveryFixture() {
        val fixture = JSONObject(File(core, "fixtures/pairing-code.json").readText())
        val now = fixture.getLong("nowMs")
        val cases = fixture.getJSONArray("cases")
        assertTrue("the fixture has too few cases to prove anything", cases.length() >= 15)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val expect = c.getJSONObject("expect")
            val expected = if (expect.getBoolean("ok")) {
                PairingCode.Reading.Ok(
                    expect.getString("gatewayUrl"),
                    expect.getString("bootstrapToken"),
                    if (expect.isNull("expiresAtMs")) null else expect.getLong("expiresAtMs"),
                )
            } else {
                PairingCode.Reading.Refused(expect.getString("reason"))
            }
            assertEquals(c.getString("name"), expected, reader.read(c.getString("input"), now))
        }
    }

    @Test
    fun aRefusalSaysWhyInTheSpecWords() {
        val errors = JSONObject(File(core, "spec/pairing-code.json").readText()).getJSONObject("copy").getJSONObject("errors")
        assertEquals(errors.getString("expired"), reader.message("expired"))
        assertEquals(errors.getString("invalid"), reader.message("not-a-reason"))
        assertEquals("Scan QR code", reader.copy.getString("scan"))
    }

    @Test
    fun aCodeForAGatewayAlreadyListedPicksIt() {
        assertTrue(SettingsHost.sameAddress("https://gateway.example.ts.net", "https://gateway.example.ts.net/"))
        assertFalse(SettingsHost.sameAddress("https://gateway.example.ts.net/", "https://other.example.ts.net/"))
        assertFalse(SettingsHost.sameAddress("https://gateway.example.ts.net/", "http://gateway.example.ts.net/"))
    }
}
