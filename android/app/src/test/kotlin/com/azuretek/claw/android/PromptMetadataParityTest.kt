package com.azuretek.claw.android

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parity with core/prompt-metadata.js, proven against core/fixtures/prompt-metadata.json,
 * the golden pairs core/test/fixtures.test.js and the iPhone's PromptMetadataParityTests
 * assert: the same header rule, field order, value rules and identity composition,
 * reproduced rather than described. The script itself is not ported, so what is asserted
 * about it is that the installation hands over the bytes core/spec/prompt-metadata.json owns.
 */
class PromptMetadataParityTest {
    private val spec = JSONObject(File("../../core", "spec/prompt-metadata.json").readText())
    private val fixture = JSONObject(File("../../core", "fixtures/prompt-metadata.json").readText())
    private val metadata = PromptMetadata(spec)

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

    @Test
    fun theMarkerIsOpenClawsOwn() {
        assertEquals("\u27E6openclaw:ctx\u27E7", metadata.marker)
        assertEquals(fixture.getString("marker"), metadata.marker)
        assertEquals(fixture.getString("global"), metadata.global)
    }

    @Test
    fun cleanReproducesEveryFixture() {
        val cases = fixture.getJSONArray("clean").objects()
        assertTrue("expected clean cases in the fixture", cases.size >= 5)
        for (case in cases) {
            val input = if (case.isNull("input")) null else case.getString("input")
            assertEquals("clean(" + input + ")", case.getString("output"), metadata.clean(input))
        }
    }

    @Test
    fun formatBlockReproducesEveryFixture() {
        val cases = fixture.getJSONArray("block").objects()
        assertTrue("expected block cases in the fixture", cases.size >= 2)
        for (case in cases) {
            val facts = case.getJSONObject("metadata").let { m -> m.keys().asSequence().associateWith { m.getString(it) } }
            // A case without a client is the desktop's default on the JS side, the call the desktop makes.
            val client = case.optString("client").ifEmpty { "desktop" }
            assertEquals(case.getString("name"), case.getString("output"), metadata.formatBlock(facts, client))
        }
    }

    @Test
    fun clientIdentityReproducesEveryFixture() {
        for (case in fixture.getJSONArray("clientIdentity").objects()) {
            val input = case.getJSONObject("input")
            assertEquals(case.getString("output"), metadata.clientIdentity(input.getString("label"), input.getString("version")))
        }
    }

    @Test
    fun thisClientsBlockIsThePhonesShapeWithItsOwnFacts() {
        val facts = metadata.facts("Pixel", "15", "Google Pixel 8 (shiba)", "en-US", "Europe/London", "Núcleo (nucleo-android)", "9.9.9")
        assertEquals("the fields this client can answer for, in the spec's order", listOf("host", "os", "locale", "timezone", "client"), metadata.fields.filter { it in facts })
        assertFalse("a phone has no OS account to report", facts.containsKey("user"))
        assertFalse("a phone has no home directory to report", facts.containsKey("home"))
        assertEquals("Android 15 on Google Pixel 8 (shiba)", facts["os"])
        assertEquals("Núcleo (nucleo-android) 9.9.9", facts["client"])
        val lines = metadata.formatBlock(facts).split("\n")
        assertEquals("Mobile client context: \u27E6openclaw:ctx\u27E7", lines.first())
        assertEquals(metadata.framing, lines.subList(1, 1 + metadata.framing.size))
        assertEquals(metadata.closing, lines.takeLast(metadata.closing.size))
        assertEquals("one header, always", 1, lines.count { it.contains(metadata.marker) })
        assertFalse("no blank line inside the block, or it would end early", lines.any { it.isBlank() })
    }

    @Test
    fun theInstallationIsTheConfigurationThenTheSpecsScript() {
        val hook = spec.getJSONArray("hook").let { h -> (0 until h.length()).joinToString("\n") { h.getString(it) } }
        assertFalse("the spec's hook is empty, so this test would prove nothing", hook.isEmpty())
        assertEquals("the script this app installs is the one the spec owns", hook, metadata.script)
        assertEquals(fixture.getJSONObject("hook").getInt("lines"), metadata.script.split("\n").size)
        val block = metadata.formatBlock(metadata.facts("Pixel", "15", "Pixel 8", "en-US", "UTC", "Núcleo (nucleo-android)", "9.9.9"))
        val installation = metadata.installation(true, block)
        assertTrue("the shared script is installed unchanged, last", installation.endsWith("\n" + hook))
        val statement = installation.removeSuffix("\n" + hook)
        assertTrue(statement, statement.startsWith("window." + spec.getString("global") + " = {"))
        // The keys the hook reads, sorted as the iPhone writes them, and the block as JSON.stringify writes it.
        val config = JSONObject(statement.removePrefix("window." + spec.getString("global") + " = ").removeSuffix(";"))
        assertEquals(setOf("block", "enabled", "header", "marker"), config.keySet())
        assertEquals(true, config.getBoolean("enabled"))
        assertEquals(block, config.getString("block"))
        assertEquals(spec.getString("marker"), config.getString("marker"))
        assertEquals("Mobile client context: " + spec.getString("marker"), config.getString("header"))
        assertTrue(statement.indexOf("\"block\"") < statement.indexOf("\"enabled\""))
        assertTrue(statement.indexOf("\"header\"") < statement.indexOf("\"marker\""))
    }

    @Test
    fun theContextIsOffUntilTheReaderTurnsItOn() {
        val config = Config.blank { "id" }
        assertFalse("a fresh config sends no block", config.promptMetadata)
        val statement = metadata.configuration(config.promptMetadata, "Mobile client context: " + metadata.marker)
        assertTrue(statement, statement.contains("\"enabled\":false"))
        assertTrue("the block is still composed, ready to send", statement.contains("\"block\":\"Mobile client context"))
    }

    @Test
    fun theScriptCarriesNothingPlatformSpecific() {
        for (part in fixture.getJSONObject("hook").getJSONArray("contains").let { c -> (0 until c.length()).map { c.getString(it) } }) {
            assertTrue("the script should still mention " + part, metadata.script.contains(part))
        }
        for (platform in listOf("nucleo-android", "nucleo-mobile", "nucleo-desktop", "android.", "UIKit")) {
            assertFalse(platform + " does not belong in the shared script", metadata.script.contains(platform))
        }
    }
}
