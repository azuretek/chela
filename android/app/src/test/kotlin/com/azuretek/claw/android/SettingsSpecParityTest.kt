package com.azuretek.claw.android

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shared Settings surface's split for this client, against core/spec/settings.json:
 * the same three checks the iPhone's SettingsSpecTests make, read from the spec and
 * from this app's own source.
 */
class SettingsSpecParityTest {
    private val spec = JSONObject(File("../../core", "spec/settings.json").readText())
    private val sources = File("src/main/kotlin/com/azuretek/claw/android")
    private val host = File(sources, "SettingsHost.kt").readText()

    private fun declared(group: String): List<String> {
        val list: JSONArray = spec.getJSONArray(group)
        return (0 until list.length()).map { list.getJSONObject(it) }
            .filter { e -> e.getJSONArray("clients").let { c -> (0 until c.length()).any { c.getString(it) == SettingsHost.CLIENT } } }
            .map { it.getString("id") }
    }

    /** Every command label inside SettingsHost.run's one `when`, read from the source. */
    private fun implemented(): Set<String> {
        val start = host.indexOf("when (command) {")
        assertTrue("the command switch was not found in SettingsHost.kt", start >= 0)
        val body = host.substring(start, host.indexOf("\n        }\n", start))
        return Regex("\"([a-zA-Z]+)\" ->").findAll(body).map { it.groupValues[1] }.toSet()
    }

    @Test
    fun thisClientsCommandsAreExactlyWhatTheHostImplements() {
        assertNotNull("the spec does not know the client", spec.getJSONObject("clients").optJSONObject(SettingsHost.CLIENT))
        val declared = declared("commands")
        assertFalse("the spec gives this client no commands", declared.isEmpty())
        val implemented = implemented()
        assertTrue("only " + implemented.size + " commands are implemented", implemented.size >= 8)
        for (command in declared) assertTrue("the spec gives android $command and SettingsHost does not implement it", command in implemented)
        for (command in implemented) assertTrue("SettingsHost implements $command, which the spec does not give android", command in declared)
    }

    @Test
    fun theHostRaisesEveryEventTheSpecDeclaresForThisClient() {
        val events = declared("events")
        assertFalse(events.isEmpty())
        val app = sources.listFiles()!!.filter { it.name.endsWith(".kt") }.joinToString("\n") { it.readText() }
        for (event in events) assertTrue("nothing in the app raises the $event event", app.contains("emit(\"$event\")"))
    }

    @Test
    fun everyAbsenceOnThisClientHasAReason() {
        var absent = 0
        for (group in listOf("tabs", "settings")) {
            val list = spec.getJSONArray(group)
            for (i in 0 until list.length()) {
                val entry = list.getJSONObject(i)
                val clients = entry.getJSONArray("clients").let { c -> (0 until c.length()).map { c.getString(it) } }
                if (SettingsHost.CLIENT in clients) continue
                assertTrue(entry.getString("id") + " is absent on this client with no reason given", entry.optJSONObject("absent")?.optString(SettingsHost.CLIENT).orEmpty().length > 20)
                absent += 1
            }
        }
        assertTrue("expected entries this client does not have", absent > 0)
        assertEquals("the gateways tab is this client's", true, declared("tabs").contains("gateways"))
    }

    @Test
    fun theAddGatewayReplyCarriesTheCreatedEntrySoTheFormSavesInOnePass() {
        val start = host.indexOf("\"addGateway\" ->")
        val body = host.substring(start, host.indexOf("\"updateGateway\" ->", start))
        assertTrue("the addGateway case does not create anything", body.contains("store.add("))
        assertTrue("the reply carries no entry", body.contains("put(\"added\""))
        assertTrue("a refused address is not reported as a refusal", body.contains("refusedState()"))
    }
}
