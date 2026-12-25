package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The login gate's watcher and the cover it drives, against core/spec/login-gate-connect.json,
 * the file core/test/login-gate-connect.test.js and LoginGateConnectParityTests.swift read.
 * The script is the file's one copy; the cover rules are createLoginGateCover's, driven
 * through a clock with no time in it.
 */
class LoginGateConnectParityTest {
    private val core = File("../../core")
    private val spec = JSONObject(File(core, "spec/login-gate-connect.json").readText())
    private val gate = LoginGateConnect(spec)

    @Test
    fun theScriptIsReadAndPostsOnThePairingChannel() {
        val hook = spec.getJSONArray("hook")
        assertEquals((0 until hook.length()).joinToString("\n") { hook.getString(it) }, gate.script)
        val pairing = Pairing(JSONObject(File(core, "spec/pairing.json").readText()))
        assertTrue("the watcher posts where the pairing observer does", gate.script.contains("messageHandlers." + pairing.messageName))
        // And the transport this client installs defines that handler.
        assertTrue(GatewayTransport.prelude(listOf(pairing.messageName)).contains(JsonText.quote(pairing.messageName)))
    }

    @Test
    fun reportsAreNarrowedToTheKindsTheSpecNames() {
        val reports = spec.getJSONObject("reports")
        assertEquals(LoginGateConnect.Report("pressed"), gate.read(reports.getString("pressed"), null))
        assertEquals(LoginGateConnect.Report("failed", "Gateway unreachable"), gate.read(reports.getString("failed"), "  Gateway \n unreachable "))
        assertNull(gate.read("made-up", null))
        assertEquals(160, gate.read(reports.getString("gateShown"), "x".repeat(400))!!.title.length)
    }

    @Test
    fun theGateHoldIsBoundedAndShorterThanAPress() {
        assertEquals(spec.getLong("gateMs"), gate.gateMs)
        assertEquals(spec.getLong("deadlineMs"), gate.deadlineMs)
        assertTrue(gate.gateMs in 1 until gate.deadlineMs)
    }

    private class Recorder {
        val events = mutableListOf<String>()
    }

    private fun cover(clock: TestScheduler, recorder: Recorder) = LoginGateCover(
        clock, gate.deadlineMs, gate.gateMs,
        cover = { recorder.events.add("cover") },
        lift = { recorder.events.add("lift:" + it) },
        fail = { why, title -> recorder.events.add("fail:" + why + ":" + title) },
    )

    @Test
    fun pressingConnectCoversUntilTheInterfaceRendered() {
        val clock = TestScheduler()
        val r = Recorder()
        val c = cover(clock, r)
        c.report(LoginGateConnect.Report("pressed"))
        assertTrue(c.active)
        c.report(LoginGateConnect.Report("rendered"))
        assertEquals(listOf("cover", "lift:rendered"), r.events)
        assertEquals(0, clock.armed)
    }

    @Test
    fun aPressNobodyAnswersFailsOnTheDeadlineAndNeverLifts() {
        val clock = TestScheduler()
        val r = Recorder()
        val c = cover(clock, r)
        c.report(LoginGateConnect.Report("pressed"))
        assertEquals(listOf(gate.deadlineMs), clock.delays)
        clock.tick()
        c.report(LoginGateConnect.Report("rendered"))
        assertEquals(listOf("cover", "fail:deadline:"), r.events)
    }

    @Test
    fun aRefusalLandsOnTheFailedState() {
        val r = Recorder()
        val c = cover(TestScheduler(), r)
        c.report(LoginGateConnect.Report("pressed"))
        c.report(LoginGateConnect.Report("failed", "Gateway unreachable"))
        assertEquals(listOf("cover", "fail:refused:Gateway unreachable"), r.events)
    }

    @Test
    fun aGateThatStaysUpFailsTheCoverRatherThanLiftingIt() {
        val clock = TestScheduler()
        val r = Recorder()
        val c = cover(clock, r)
        c.report(LoginGateConnect.Report("gateShown", "Gateway unreachable"))
        assertEquals(listOf(gate.gateMs), clock.delays)
        clock.tick()
        assertEquals(listOf("cover", "fail:gate:Gateway unreachable"), r.events)
    }

    @Test
    fun aGateThatGoesAwayAgainLiftsTheCover() {
        val clock = TestScheduler()
        val r = Recorder()
        val c = cover(clock, r)
        c.report(LoginGateConnect.Report("gateShown"))
        c.report(LoginGateConnect.Report("gateGone"))
        clock.tick()
        assertEquals(listOf("cover", "lift:gate-gone"), r.events)
    }

    @Test
    fun aNewDocumentForgetsTheLastOnesGate() {
        val clock = TestScheduler()
        val r = Recorder()
        val c = cover(clock, r)
        c.report(LoginGateConnect.Report("gateShown"))
        c.report(LoginGateConnect.Report("pageReady"))
        clock.tick()
        assertFalse(c.onGate)
        assertEquals(listOf("cover"), r.events)
    }

    @Test
    fun aReportWithNoPressIsIgnoredAndALoadOfOurOwnVoidsThePress() {
        val clock = TestScheduler()
        val r = Recorder()
        val c = cover(clock, r)
        c.report(LoginGateConnect.Report("rendered"))
        c.report(LoginGateConnect.Report("failed", "x"))
        assertTrue(r.events.isEmpty())
        c.report(LoginGateConnect.Report("pressed"))
        c.cancel()
        clock.tick()
        assertEquals(listOf("cover"), r.events)
    }
}
