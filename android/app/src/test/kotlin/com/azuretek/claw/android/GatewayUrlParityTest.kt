package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The fragment handoff, against the golden cases core/test/fixtures.test.js and
 * GatewayURLParityTests.swift read from core/fixtures/gateway-url.json.
 */
class GatewayUrlParityTest {
    private val core = File("../../core")

    @Test
    fun withTokenHandoffReproducesEveryFixture() {
        val cases = JSONObject(File(core, "fixtures/gateway-url.json").readText()).getJSONArray("cases")
        assertTrue("the fixture has no cases, so this test would prove nothing", cases.length() >= 8)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val token = if (c.isNull("token")) null else c.getString("token")
            // Every case is compared, the unparseable address included: a string port can
            // hand the raw text back exactly as the shared module does.
            assertEquals(c.getString("name"), c.getString("output"), GatewayUrl.withTokenHandoff(c.getString("url"), token))
        }
    }

    @Test
    fun theBootstrapTokenLandsOnTheFragmentUnderItsOwnKey() {
        assertEquals(
            "https://example-host.example.ts.net/#bootstrapToken=setup123",
            GatewayUrl.withBootstrapHandoff("https://example-host.example.ts.net/", "setup123"),
        )
        assertEquals(
            "https://example-host.example.ts.net/#tab=chat&bootstrapToken=boot",
            GatewayUrl.withBootstrapHandoff("https://example-host.example.ts.net/#tab=chat", "boot"),
        )
    }

    @Test
    fun anEmptyTokenLeavesAnAddressThatAlreadyHasAFragmentAlone() {
        val url = "https://example-host.example.ts.net/#tab=chat"
        assertEquals(url, GatewayUrl.withTokenHandoff(url, ""))
        assertEquals(url, GatewayUrl.withTokenHandoff(url, null))
        assertEquals(url, GatewayUrl.withBootstrapHandoff(url, null))
    }

    @Test
    fun theTwoHandoffsCoexistWithoutClobbering() {
        val both = GatewayUrl.withBootstrapHandoff(GatewayUrl.withTokenHandoff("https://example-host.example.ts.net/", "shared"), "setup")
        assertEquals("https://example-host.example.ts.net/#token=shared&bootstrapToken=setup", both)
    }

    @Test
    fun anAddressWithNoSchemeAndHostIsHandedBackUntouched() {
        assertEquals("//example-host.example.ts.net", GatewayUrl.withTokenHandoff("//example-host.example.ts.net", "abc123"))
        // A web address with no path gains one, as the URL class serializes it.
        assertEquals("https://example-host.example.ts.net/#token=abc", GatewayUrl.withTokenHandoff("https://example-host.example.ts.net", "abc"))
    }
}
