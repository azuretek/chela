package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parity with capability() and policy() in core/updates.js, against the same golden
 * cases core/test/updates.test.js and the iPhone's UpdatePolicyParityTests assert
 * (core/fixtures/updates.json, its cases). Every case goes through policy(), which
 * answers the four fields the fixture pins, canInstall among them.
 */
class UpdatePolicyParityTest {
    private val core = File("../../core")
    private val updates = UpdatePolicy(JSONObject(File(core, "spec/updates.json").readText()))

    @Test
    fun policyReproducesEveryFixture() {
        val cases = JSONObject(File(core, "fixtures/updates.json").readText()).getJSONArray("cases")
        assertTrue("the fixture has no cases, so this test would prove nothing", cases.length() > 0)
        var android = 0
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val input = c.getJSONObject("input")
            val output = c.getJSONObject("output")
            val platform = input.getString("platform")
            if (platform == UpdatePolicy.PLATFORM) android += 1
            val plan = updates.policy(
                platform,
                input.getBoolean("packaged"),
                macSigned = input.optBoolean("macSigned", true),
                appImage = input.optBoolean("appImage", false),
                autoUpdate = input.optBoolean("autoUpdate", true),
            )
            val name = c.getString("name")
            assertEquals(name, output.getString("action"), plan.action)
            assertEquals(name, output.getBoolean("check"), plan.check)
            assertEquals(name, output.getBoolean("autoDownload"), plan.autoDownload)
            assertEquals(name, output.getBoolean("canInstall"), plan.canInstall)
        }
        assertTrue("the fixture carries no case for this client's own platform", android >= 2)
    }

    /** This client's answer, pinned apart from the fixture so a fixture edit cannot quietly take it. */
    @Test
    fun androidInstallsItsOwnUpdateOnceThePersonSaysYes() {
        val plan = updates.forThisBuild(release = true)
        assertEquals(updates.install, plan.action)
        assertTrue(plan.check)
        assertTrue("the system installer applies a verified APK", plan.canInstall)
        assertFalse("nothing is fetched before the person says yes", plan.autoDownload)
        assertNotEquals(plan.reason, updates.capability("freebsd", true).reason)
        assertNotEquals(plan.reason, updates.capability("ios", true).reason)
        assertEquals(updates.manual, updates.forThisBuild(release = true, autoUpdate = false).action)
        val debug = updates.forThisBuild(release = false)
        assertEquals(updates.none, debug.action)
        assertFalse("a debug build does not check at launch", debug.check)
    }

    @Test
    fun theActionNamesAreTheSpecs() {
        val actions = JSONObject(File(core, "spec/updates.json").readText()).getJSONObject("actions")
        assertEquals(actions.getString("install"), updates.install)
        assertEquals(actions.getString("manual"), updates.manual)
        assertEquals(actions.getString("notify"), updates.notify)
        assertEquals(actions.getString("none"), updates.none)
    }
}
