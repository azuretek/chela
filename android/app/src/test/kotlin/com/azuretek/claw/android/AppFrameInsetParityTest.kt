package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The published frame against core/spec/app-frame-inset.json, the file
 * core/test/app-frame-inset.test.js and AppFrameInsetTests.swift read.
 */
class AppFrameInsetParityTest {
    private val spec = JSONObject(File("../../core", "spec/app-frame-inset.json").readText())
    private val inset = AppFrameInset(spec)

    @Test
    fun theSpecWasReadIntoEveryField() {
        assertEquals(spec.getString("global"), inset.global)
        assertEquals(setOf("top", "right", "bottom", "left"), inset.properties.keys)
        assertTrue(inset.clampSelectors.contains("openclaw-assistant-panel"))
        assertTrue(inset.boundSelectors.contains(".shell"))
        assertEquals(listOf("top"), inset.boundCapEdges)
        val script = spec.getJSONArray("script")
        assertEquals((0 until script.length()).joinToString("\n") { script.getString(it) }, inset.script)
    }

    @Test
    fun theInstallationHandsOverTheSpecThenTheNumbersThenTheScript() {
        val source = inset.installation(59.0, 34.0)
        val config = source.indexOf(spec.getString("configGlobal") + " =")
        val numbers = source.indexOf("\"top\":59")
        val script = source.indexOf("__clawFrameInset = { set: set")
        assertTrue("the spec's fields first", config >= 0)
        assertTrue("then this client's numbers, as numbers", numbers > config)
        assertTrue(source.contains("\"bottom\":34"))
        assertTrue("and the shared script last", script > numbers)
        assertTrue("the marker the clamp is gated on is handed over", source.contains(JsonText.quote(spec.getString("marker"))))
    }

    @Test
    fun zeroIsPublishedRatherThanOmitted() {
        val source = inset.installation(0.0, 0.0)
        assertTrue(source.contains("\"top\":0"))
        assertTrue(source.contains("\"bottom\":0"))
        assertTrue("a negative band is never published", inset.insetJson(-3.0, 0.4).contains("\"top\":0"))
    }

    @Test
    fun theSetterStatementCallsTheSetterTheScriptLeft() {
        val source = inset.setStatement(12.0, 0.0)
        assertTrue(source.contains("window." + inset.global))
        assertTrue(source.contains(".set("))
        assertTrue(source.contains("\"top\":12"))
    }
}
