package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The outbox reconcile against core/spec/outbox-reconcile.json, the file
 * core/test/outbox-reconcile.test.js and OutboxReconcileParityTests.swift read.
 */
class OutboxReconcileParityTest {
    private val spec = JSONObject(File("../../core", "spec/outbox-reconcile.json").readText())
    private val port = OutboxReconcile(spec)

    @Test
    fun theInstalledScriptIsTheFileTheOtherClientsRead() {
        val hook = spec.getJSONArray("hook")
        val expected = (0 until hook.length()).joinToString("\n") { hook.getString(it) }
        assertFalse("the spec's hook is empty, so this would prove nothing", expected.isEmpty())
        assertEquals(expected, port.script)
        assertEquals(spec.getString("global"), port.global)
    }

    @Test
    fun theSharedScriptCarriesNothingFromThisClient() {
        for (foreign in listOf("nucleo-android", "nucleo-desktop", "webkit.messageHandlers", "postMessage", "localStorage", "chelaGateway")) {
            assertFalse("$foreign does not belong in the shared script", port.script.contains(foreign))
        }
    }

    @Test
    fun theScriptIsInstalledAtDocumentStartOnTheGatewayPage() {
        // GatewaySession.persistent() is the list installed with addDocumentStartJavaScript
        // before the first load, so the script being in it is the document-start install.
        val session = File("src/main/kotlin/com/azuretek/claw/android/GatewaySession.kt").readText()
        val persistent = session.substring(session.indexOf("private fun persistent()"), session.indexOf("private fun perLoadScripts()"))
        assertTrue("GatewaySession does not install OutboxReconcile.script at document start", persistent.contains("outbox.script,"))
    }
}
