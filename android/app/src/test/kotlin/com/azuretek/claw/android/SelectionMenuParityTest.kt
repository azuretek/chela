package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The selection menu against core/spec/selection-menu.json, the file
 * core/test/selection-menu.test.js and SelectionMenuParityTests.swift read: the script is
 * that file's one copy, and every case is answered the way the file says.
 */
class SelectionMenuParityTest {
    private val spec = JSONObject(File("../../core", "spec/selection-menu.json").readText())
    private val menu = SelectionMenu(spec)

    @Test
    fun theInstalledScriptIsTheFileTheIPhoneInstalls() {
        val lines = spec.getJSONArray("script")
        val expected = (0 until lines.length()).joinToString("\n") { lines.getString(it) }
        assertFalse(expected.isEmpty())
        assertEquals(expected, menu.script)
        assertEquals(spec.getString("messageName"), menu.messageName)
        assertEquals(spec.getString("toolbarMarker"), menu.toolbarMarker)
        assertTrue("the script posts under the spec's name", menu.script.contains("'" + menu.messageName + "'"))
    }

    @Test
    fun everyCaseIsAnsweredTheWayTheSpecSays() {
        val cases = spec.getJSONArray("cases")
        assertTrue(cases.length() >= 5)
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val report = if (case.isNull("report")) null else SelectionMenu.Report.from(case.getJSONObject("report"))
            assertEquals(case.getString("name"), case.getBoolean("systemMenu"), SelectionMenu.systemMenuAllowed(report))
        }
    }

    @Test
    fun onlyAWellFormedReportIsRead() {
        assertEquals(SelectionMenu.Report(editable = false, toolbar = true), SelectionMenu.Report.from(JSONObject("{\"editable\":false,\"toolbar\":true}")))
        assertNull(SelectionMenu.Report.from(JSONObject("{\"editable\":\"no\",\"toolbar\":true}")))
        assertNull(SelectionMenu.Report.from("toolbar"))
    }
}
