package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The registration this phone hands the gateway page names its app, by the rule
 * core/test/client-identity.test.js and PushRegistrationParityTests.swift assert
 * against the same file, core/fixtures/push-registration.json.
 */
class PushRegistrationParityTest {
    private val fixture = JSONObject(File("../../core/fixtures/push-registration.json").readText())

    private fun client(identity: JSONObject): JSONObject =
        ClientIdentity.registrationClient(identity.getString("product"), identity.getString("client"), identity.getString("buildVersion"))

    private fun asMap(json: JSONObject): Map<String, Any?> = json.keys().asSequence().associateWith { key ->
        when (val value = json.get(key)) {
            is JSONObject -> asMap(value)
            is org.json.JSONArray -> (0 until value.length()).map { value.get(it) }
            else -> value
        }
    }

    @Test
    fun theAppIsNamedByItsIdProductAndVersionTheWayTheOtherClientsNameIt() {
        val cases = fixture.getJSONArray("clients")
        assertTrue("the fixture has no cases, so this test would prove nothing", cases.length() > 0)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            assertEquals(c.getString("name"), asMap(c.getJSONObject("client")), asMap(client(c.getJSONObject("identity"))))
        }
    }

    @Test
    fun everyAndroidRegistrationIsTheOneTheFixtureNames() {
        val all = fixture.getJSONArray("registrations")
        val cases = (0 until all.length()).map { all.getJSONObject(it) }.filter { it.getString("platform") == "android" }
        assertTrue("the fixture has no Android registration, so this test would prove nothing", cases.isNotEmpty())
        for (c in cases) {
            val body = Push.registrationBody(c.getString("token"), c.getString("key"), c.getBoolean("acceptsClear"), client(c.getJSONObject("identity")))
            assertEquals(c.getString("name") + ": nothing else is handed over, and nothing is missing", asMap(c.getJSONObject("registration")), asMap(body))
        }
    }
}
