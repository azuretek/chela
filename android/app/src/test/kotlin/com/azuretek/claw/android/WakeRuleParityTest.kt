package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The event orders that stranded a queued message, walked through core/spec/wake.json
 * with this client's own platform names: the cases core/test/wake.test.js walks on
 * core/wake.js and WakeRuleTests.swift walks on the iPhone.
 */
class WakeRuleParityTest {
    private val spec = JSONObject(File("../../core", "spec/wake.json").readText())
    private val rule = WakeRule(spec)

    private class Run(val actions: List<String>, val reconnects: Int, val state: String)

    private fun run(raws: List<String>): Run {
        val wake = WakeMonitor(rule)
        var reconnects = 0
        wake.reconnect = { reconnects += 1 }
        val actions = raws.map { wake.report(it) }
        return Run(actions, reconnects, wake.state)
    }

    @Test
    fun backgroundThenForegroundReconnectsOnce() {
        val r = run(listOf("lifecycle:stop", "lifecycle:start", "lifecycle:start", "page:rendered"))
        assertEquals(listOf("none", "reconnect", "none", "uncover"), r.actions)
        assertEquals(1, r.reconnects)
        assertEquals("awake", r.state)
    }

    @Test
    fun foregroundWithNoNetworkWaitsForTheNetwork() {
        val r = run(listOf("lifecycle:stop", "ConnectivityManager:lost", "lifecycle:start", "ConnectivityManager:available", "page:rendered"))
        assertEquals(listOf("none", "none", "none", "reconnect", "uncover"), r.actions)
        assertEquals(1, r.reconnects)
    }

    @Test
    fun aMissedHeartbeatWhileOpenReconnects() {
        assertEquals(listOf("reconnect", "uncover"), run(listOf("page:socket-dropped", "page:rendered")).actions)
    }

    @Test
    fun aNetworkChangeReconnects() {
        assertEquals(1, run(listOf("ConnectivityManager:network-changed")).reconnects)
    }

    @Test
    fun everyRuleEventHasAnAndroidNameAndEveryNameIsTheRules() {
        val table = spec.getJSONObject("platformEvents").optJSONObject("android")
        assertNotNull("the spec gives this client no platform events", table)
        val events = spec.getJSONArray("events").let { e -> (0 until e.length()).map { e.getString(it) } }
        for (event in events) assertTrue("no Android event reports $event", table!!.has(event) && table.getJSONArray(event).length() > 0)
        for (event in table!!.keys()) assertTrue("$event is not an event of the rule", event in events)
        assertEquals(null, rule.event("scenePhase:background"))
    }

    @Test
    fun anUnknownEventOrStateChangesNothing() {
        assertEquals("awake" to "none", rule.step("awake", "nope"))
        assertEquals("nope" to "none", rule.step("nope", "wake"))
        assertEquals("none", WakeMonitor(rule).report("not-a-platform-event"))
    }
}
