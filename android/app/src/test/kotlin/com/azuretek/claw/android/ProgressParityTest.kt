package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The loading bar's curve against core/fixtures/progress.json, the golden pairs
 * core/test/fixtures.test.js asserts on core/progress.js and ProgressParityTests.swift on
 * the iPhone, with the curve's numbers read from core/spec/progress.json.
 */
class ProgressParityTest {
    private val core = File("../../core")
    private val progress = Progress(JSONObject(File(core, "spec/progress.json").readText()))
    private val fixture = JSONObject(File(core, "fixtures/progress.json").readText())

    @Test
    fun percentReproducesEveryFixture() {
        val cases = fixture.getJSONArray("cases")
        assertTrue(cases.length() >= 40)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val input = c.getJSONObject("input")
            val got = progress.percent(
                milestone = input.optString("milestone", progress.start),
                sinceMs = input.optDouble("sinceMs", 0.0),
                failed = input.optBoolean("failed", false),
            )
            assertEquals(input.toString(), c.getInt("output"), got)
        }
    }

    @Test
    fun aLateMilestoneNeverMovesTheBarBack() {
        assertTrue(progress.isAhead("dom", "navigated"))
        assertFalse(progress.isAhead("navigated", "dom"))
        assertFalse(progress.isAhead("start", "start"))
        assertEquals(listOf("start", "navigated", "dom", "done"), progress.order)
    }
}
