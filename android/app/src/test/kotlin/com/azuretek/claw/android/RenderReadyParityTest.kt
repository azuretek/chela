package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parity with core/spec/render-ready.json, and the cover gate that uses it: the cases
 * the iPhone's RenderReadyParityTests and PageCoverTests assert, and createCoverGate's in
 * core/test/render-ready.test.js, driven through a clock with no time in it.
 */
class RenderReadyParityTest {
    private val spec = JSONObject(File("../../core", "spec/render-ready.json").readText())
    private val ready = RenderReady(spec)

    @Test
    fun theProbeIsReadAndWaitsForAPaint() {
        val probe = ready.probe
        assertNotNull("the spec carries no probe, so the cover would lift on the load", probe)
        val lines = spec.getJSONArray("probe")
        assertEquals((0 until lines.length()).joinToString("\n") { lines.getString(it) }, probe)
        assertTrue(probe!!.contains("first-contentful-paint"))
        assertTrue(probe.startsWith("new Promise"))
        assertEquals(spec.getLong("backstopMs"), ready.backstopMs)
        assertTrue(ready.backstopMs > 0)
        // The installed statement runs the spec's own bytes and answers over the transport.
        val statement = ready.installation(7)!!
        assertTrue(statement.contains(probe))
        assertTrue(statement.contains("messageHandlers." + RenderReady.MESSAGE_NAME))
        assertTrue(statement.contains("generation: 7"))
        assertTrue(GatewayTransport.prelude(listOf(RenderReady.MESSAGE_NAME)).contains(JsonText.quote(RenderReady.MESSAGE_NAME)))
        assertNull("no probe, no statement", RenderReady(JSONObject()).installation(1))
    }

    private class Run {
        val lifts = mutableListOf<String>()
        val probed = mutableListOf<Int>()
        val clock = TestScheduler()
        val gate = CoverGate(clock, 4000, { probed.add(it); true }, { lifts.add(it) })
    }

    @Test
    fun aLoadIsCoveredUntilThePagePaints() {
        val r = Run()
        r.gate.hold()
        r.gate.loaded()
        assertTrue("the load finishing must not lift the cover: the page has not painted yet", r.lifts.isEmpty())
        assertFalse(r.gate.rendered)
        r.gate.painted(r.probed.last())
        assertEquals(listOf("rendered"), r.lifts)
        assertTrue(r.gate.rendered)
        assertEquals("the backstop is taken away once the page painted", 0, r.clock.armed)
    }

    @Test
    fun aPageThatNeverPaintsIsReleasedByTheBackstop() {
        val r = Run()
        r.gate.loaded()
        assertEquals(listOf(4000L), r.clock.delays)
        r.clock.tick()
        assertEquals(listOf("backstop"), r.lifts)
        r.gate.painted(r.probed.last())
        assertEquals("a late paint is not a second lift", listOf("backstop"), r.lifts)
    }

    @Test
    fun aRetryIsNotUncoveredByTheLoadBeforeIt() {
        val r = Run()
        r.gate.loaded()
        val first = r.probed.last()
        r.gate.hold()
        r.gate.painted(first)
        r.clock.tick()
        assertTrue("the earlier load painting must not lift the cover a later load raised", r.lifts.isEmpty())
        r.gate.loaded()
        r.gate.painted(first)
        assertTrue("an answer for an older load is not this load's", r.lifts.isEmpty())
        r.gate.painted(r.probed.last())
        assertEquals(listOf("rendered"), r.lifts)
    }

    @Test
    fun aProbeThatRejectsOrCannotRunStillLetsGo() {
        val r = Run()
        r.gate.loaded()
        r.gate.painted(r.probed.last(), "probe-failed")
        assertEquals(listOf("probe-failed"), r.lifts)
        val lifts = mutableListOf<String>()
        CoverGate(TestScheduler(), 4000, { false }, { lifts.add(it) }).loaded()
        assertEquals(listOf("no-probe"), lifts)
    }
}
