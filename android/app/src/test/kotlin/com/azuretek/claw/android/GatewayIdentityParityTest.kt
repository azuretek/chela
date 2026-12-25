package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Whether an address is an OpenClaw gateway, against the golden cases
 * core/test/gateway-identity.test.js and GatewayIdentityParityTests.swift read from
 * core/fixtures/gateway-identity.json. What is pinned is the decision, ok and strength;
 * the sentences are the spec's, read from core/spec/gateway-identity.json as the app
 * reads its bundled copy.
 */
class GatewayIdentityParityTest {
    private val core = File("../../core")
    private val spec = JSONObject(File(core, "spec/gateway-identity.json").readText())
    private val identity = GatewayIdentity(spec)

    private fun response(o: JSONObject?): GatewayIdentity.Response? = o?.let {
        GatewayIdentity.Response(
            if (it.isNull("status")) null else it.getInt("status"),
            if (it.isNull("contentType")) null else it.optString("contentType"),
            if (it.isNull("body")) null else it.optString("body"),
        )
    }

    private fun observed(o: JSONObject): GatewayIdentity.Observed {
        val headers = o.optJSONObject("headers")
        return GatewayIdentity.Observed(
            document = response(o.optJSONObject("document")),
            health = response(o.optJSONObject("health")),
            headers = headers?.keys()?.asSequence()?.associateWith { headers.getString(it) } ?: emptyMap(),
            error = if (o.isNull("error")) null else o.optString("error"),
        )
    }

    private fun cases() = JSONObject(File(core, "fixtures/gateway-identity.json").readText()).getJSONArray("cases")

    @Test
    fun thePortReachesTheSameVerdictOnEveryFixture() {
        val cases = cases()
        assertTrue("expected the gateway-identity fixtures", cases.length() >= 10)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val expected = c.getJSONObject("output")
            val verdict = identity.identify(observed(c.getJSONObject("observed")))
            assertEquals(name, expected.getBoolean("ok"), verdict.ok)
            assertEquals(name, if (expected.isNull("strength")) null else expected.getString("strength"), verdict.strength?.wire)
        }
    }

    @Test
    fun theFixturesCoverBothDirectionsAndBothStrengths() {
        val cases = cases()
        val seen = (0 until cases.length()).map { cases.getJSONObject(it).getJSONObject("output") }
        assertTrue(seen.any { it.getBoolean("ok") && it.optString("strength") == "payload" })
        assertTrue(seen.any { it.getBoolean("ok") && it.optString("strength") == "corroborated" })
        assertTrue(seen.any { !it.getBoolean("ok") })
    }

    @Test
    fun theMarkerIsAnAttributeSoProseCannotClaimIt() {
        assertFalse(identity.carriesPayloadMarker("<html><body>OpenClaw Control UI</body></html>"))
        assertTrue(identity.carriesPayloadMarker("<html " + spec.getJSONArray("payloadAttributes").getString(0) + "=\"x\">"))
    }

    @Test
    fun theProbeAsksTheConfiguredAddressAndItsHealthMarker() {
        val (document, health) = identity.probeTargets("https://example-host.example.ts.net/openclaw/")
        assertEquals("https://example-host.example.ts.net/openclaw/", document)
        assertEquals(
            listOf("https://example-host.example.ts.net/healthz", "https://example-host.example.ts.net/openclaw/healthz"),
            health,
        )
        assertEquals(null, identity.probeTargets("not a url").first)
        assertEquals(null, identity.probeTargets("ftp://example-host.example.ts.net/").first)
    }

    @Test
    fun aRejectionSaysWhatWasSeenAndThatNothingWasLoaded() {
        val messages = spec.getJSONObject("messages")
        val refused = identity.identify(GatewayIdentity.Observed(document = GatewayIdentity.Response(200, "text/html", "<html></html>")))
        assertEquals(messages.getString("notOpenClaw").replace("{status}", "200"), refused.message)
        val silent = identity.identify(GatewayIdentity.Observed(error = "Connection refused."))
        assertEquals(messages.getString("unreachableNoDocument").replace("{reason}", "Connection refused."), silent.message)
    }
}
