package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Android port of the update prompt's rule, asserted against the same golden pairs
 * core/test/client-support.test.js and ClientSupportParityTests.swift read.
 */
class ClientSupportParityTest {
    private val core = File("../../core")
    private val specJson = JSONObject(File(core, "spec/client-support.json").readText())
    private val spec = ClientSupport.Spec(specJson)

    @Test
    fun theInstalledScriptIsTheFileTheDesktopReads() {
        val lines = specJson.getJSONArray("script")
        assertEquals((0 until lines.length()).joinToString("\n") { lines.getString(it) }, spec.script)
        assertTrue("the script posts to the handler this client registers", spec.script.contains("handlers." + spec.messageName))
        assertEquals("releasesUrl", spec.links[ClientSupport.PLATFORM])
    }

    @Test
    fun everyCaseReadsAndDecidesTheWayTheDesktopDoes() {
        val cases = JSONObject(File(core, "fixtures/client-support.json").readText()).getJSONArray("cases")
        assertTrue("the fixture lost its cases, so this test would prove less", cases.length() >= 18)
        val notice = specJson.getJSONObject("notice")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val support = ClientSupport.read(c.getJSONObject("body"), spec)
            val want = c.optJSONObject("support")
            if (want == null) {
                assertNull(name, support)
            } else {
                assertNotNull(name, support)
                assertEquals(name, want.getString("id"), support!!.id)
                assertEquals(name, want.getString("minVersion"), support.minVersion)
                val caps = want.getJSONArray("capabilities")
                assertEquals(name, (0 until caps.length()).map { caps.getString(it) }, support.capabilities)
                assertEquals(name, want.getString("installUrl"), support.installUrl)
                assertEquals(name, want.getString("releasesUrl"), support.releasesUrl)
            }
            val prompt = ClientSupport.prompt(c.getString("current"), support, c.getString("platform"), spec, "Núcleo")
            val expected = c.optJSONObject("prompt")
            if (expected == null) {
                assertNull(name, prompt)
                continue
            }
            assertNotNull(name, prompt)
            val fill = { template: String ->
                template.replace("{app}", "Núcleo app")
                    .replace("{current}", expected.getString("current"))
                    .replace("{minimum}", expected.getString("minimum"))
            }
            assertEquals(name, expected.getString("url"), prompt!!.url)
            assertEquals(name, notice.getString("id"), prompt.id)
            assertEquals(name, notice.getString("tone"), prompt.tone)
            assertEquals(name, fill(notice.getString("message")), prompt.message)
            assertEquals(name, fill(notice.getString("detail")), prompt.detail)
            assertEquals(name, NoticeAction(notice.getString("actionLabel"), notice.getString("command")), prompt.action)
        }
    }
}
