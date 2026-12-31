package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Android port of the build-version rule, asserted against the same golden
 * pairs core/test/client-identity.test.js and ClientIdentityParityTests.swift read.
 */
class ClientIdentityParityTest {
    private val core = File("../../core")

    @Test
    fun theBuildVersionSplitsTheWayTheOtherClientsSplitIt() {
        val fixture = JSONObject(File(core, "fixtures/client-identity.json").readText())
        val cases = fixture.getJSONArray("cases")
        assertTrue("the fixture has no cases, so this test would prove nothing", cases.length() > 0)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val parts = ClientIdentity.split(c.getString("buildVersion"))
            val name = c.getString("name")
            assertEquals(name, c.getString("version"), parts.version)
            assertEquals(name, if (c.isNull("commit")) null else c.getString("commit"), parts.commit)
            assertEquals(name, c.getBoolean("dirty"), parts.dirty)
        }
    }

    @Test
    fun thePublishedObjectCarriesTheSpecFieldsInTheSpecOrder() {
        val spec = JSONObject(File(core, "spec/client-identity.json").readText())
        val fieldsArray = spec.getJSONArray("fields")
        val fields = (0 until fieldsArray.length()).map { fieldsArray.getString(it) }
        val json = ClientIdentity.identityJson("Núcleo", "nucleo-android", "0.0.1-dev.440.eccfd0ca61", fields)
        assertEquals(
            "{\"client\":\"nucleo-android\",\"commit\":\"eccfd0ca61\",\"dirty\":false,\"product\":\"Núcleo\",\"version\":\"0.0.1-dev.440\"}",
            json,
        )
        val release = JSONObject(ClientIdentity.identityJson("Núcleo", "nucleo-android", "1.0.1", fields))
        assertTrue("a release publishes commit as null, the shape the other clients publish", release.isNull("commit"))
    }
}
