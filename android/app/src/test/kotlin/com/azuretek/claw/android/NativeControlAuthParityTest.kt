package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The token handoff on the window global, against the golden cases
 * core/test/native-control-auth.test.js and NativeControlAuthParityTests.swift read from
 * core/fixtures/native-control-auth.json. The fixture's descriptor is the iPhone's; this
 * client fills the same fields with its own facts, asserted separately below.
 */
class NativeControlAuthParityTest {
    private val core = File("../../core")
    private val auth = NativeControlAuth(JSONObject(File(core, "spec/native-control-auth.json").readText()))
    private val fixture = JSONObject(File(core, "fixtures/native-control-auth.json").readText())

    private fun JSONObject.text(key: String): String? = if (isNull(key)) null else getString(key)

    @Test
    fun objectReproducesEveryFixture() {
        val cases = fixture.getJSONArray("cases")
        assertTrue("expected native-control-auth fixtures", cases.length() >= 5)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val input = c.getJSONObject("input")
            val got = JSONObject(auth.objectJson(input.text("token"), input.text("clientId"), input.text("platform"), input.text("deviceFamily")))
            assertTrue(c.getString("name") + ": " + got, c.getJSONObject("output").similar(got))
        }
    }

    @Test
    fun installationReproducesEveryFixture() {
        assertEquals(fixture.getString("global"), auth.global)
        val cases = fixture.getJSONArray("installation")
        assertTrue("expected installation fixtures", cases.length() >= 2)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val input = c.getJSONObject("input")
            // Byte for byte: the statement is one assignment of the object, with no logic around it.
            assertEquals(
                c.getString("name"),
                c.getString("output"),
                auth.installation(input.text("token"), input.text("clientId"), input.text("platform"), input.text("deviceFamily")),
            )
        }
    }

    @Test
    fun anEmptyTokenHandsNoCredentialOver() {
        assertFalse(JSONObject(auth.objectJson("")).has("token"))
        assertFalse(JSONObject(auth.objectJson(null)).has("token"))
    }

    @Test
    fun thisClientReportsTheAndroidDescriptor() {
        val client = JSONObject(auth.objectJson("example-token")).getJSONObject("client")
        assertEquals("openclaw-android", client.getString("id"))
        assertEquals("android", client.getString("platform"))
        assertEquals(auth.mode, client.getString("mode"))
        assertEquals(auth.scopes.size, client.getJSONArray("scopes").length())
        assertTrue("the Control UI builds a native descriptor only with scopes", auth.scopes.isNotEmpty())
    }
}
