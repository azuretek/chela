package com.azuretek.claw.android

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Device pairing, against the golden cases core/test/pairing.test.js and
 * PairingParityTests.swift read from core/fixtures/pairing.json: the same close read
 * into the same refusal, the same requestId out of the same reason, the same phase
 * moves, the same route and the same approve command. The data the port reads is
 * core/spec/pairing.json, loaded here from the repository as the app loads its bundled
 * copy, and the observer script is asserted to be that file's one copy.
 */
class PairingParityTest {
    private val core = File("../../core")
    private val specJson = JSONObject(File(core, "spec/pairing.json").readText())
    private val pairing = Pairing(specJson)
    private val fixture = JSONObject(File(core, "fixtures/pairing.json").readText())

    private fun refusalOf(o: Any?): Pairing.Refusal? = (o as? JSONObject)?.let {
        Pairing.Refusal(it.getString("reason"), if (it.isNull("requestId")) null else it.getString("requestId"))
    }

    private fun event(o: JSONObject): Pairing.Event? = when (o.getString("type")) {
        "connect" -> Pairing.Event.Connect
        "open" -> Pairing.Event.Open
        "confirm" -> Pairing.Event.Confirm
        "fail" -> Pairing.Event.Fail
        "close" -> Pairing.Event.Close(refusalOf(o.opt("pairing")))
        else -> null
    }

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

    @Test
    fun readPairingCloseReproducesEveryFixture() {
        val cases = fixture.getJSONArray("close").objects()
        assertTrue("expected pairing close fixtures", cases.size >= 10)
        for (c in cases) {
            val input = c.getJSONObject("input")
            val code = if (input.has("code") && !input.isNull("code")) input.getInt("code") else null
            val reason = if (input.has("reason") && !input.isNull("reason")) input.getString("reason") else null
            assertEquals(c.getString("name"), refusalOf(c.opt("output")), pairing.readPairingClose(code, reason))
        }
    }

    @Test
    fun aPolicyCloseIsPairingOnlyWithAPairingReason() {
        assertNull(pairing.readPairingClose(1008, "message too large"))
        assertNull(pairing.readPairingClose(1006, "pairing required"))
        assertNull(pairing.readPairingClose(1000, ""))
        assertNotNull(pairing.readPairingClose(1008, "pairing required"))
    }

    @Test
    fun readRequestIdReproducesEveryFixture() {
        for (c in fixture.getJSONArray("requestId").objects()) {
            assertEquals(c.getString("name"), if (c.isNull("output")) null else c.getString("output"), pairing.readRequestId(c.getString("input")))
        }
    }

    @Test
    fun nextPhaseReproducesEveryFixture() {
        var exercised = 0
        for (c in fixture.getJSONArray("phase").objects()) {
            // The JS reducer takes any string as a phase and any event type; this port's
            // phase and event are closed types, so the fixture's idle phase and tick event
            // cannot be handed to it, which is the same "unchanged" guarantee in the type
            // system. Every other case is compared, and the count is asserted.
            val from = pairing.phase(c.getString("from")) ?: continue
            val event = event(c.getJSONObject("event")) ?: continue
            assertEquals(c.getString("name"), c.getString("to"), pairing.name(pairing.nextPhase(from, event)))
            exercised += 1
        }
        assertTrue("only $exercised phase cases were compared", exercised >= 14)
    }

    @Test
    fun thePairingScreenDoesNotFlickerOrFlapAcrossRetries() {
        val cases = fixture.getJSONArray("sequence").objects()
        assertTrue("expected sequence fixtures", cases.size >= 4)
        for (c in cases) {
            var phase = pairing.phase(c.getString("from"))!!
            val events = c.getJSONArray("events").objects()
            val phases = c.getJSONArray("phases")
            assertEquals(events.size, phases.length())
            val seen = mutableListOf<String>()
            events.forEachIndexed { i, e ->
                phase = pairing.nextPhase(phase, event(e)!!)
                seen.add(pairing.name(phase))
                assertEquals(c.getString("name") + " step " + i, phases.getString(i), pairing.name(phase))
            }
            val never = c.getJSONArray("never")
            for (i in 0 until never.length()) assertFalse(c.getString("name"), never.getString(i) in seen)
        }
    }

    @Test
    fun pairingRouteReproducesEveryFixture() {
        for (c in fixture.getJSONArray("routing").objects()) {
            val got = pairing.route(pairing.phase(c.getString("from"))!!, pairing.phase(c.getString("to"))!!)
            assertEquals(c.getString("name"), if (c.isNull("output")) null else c.getString("output"), got)
        }
    }

    @Test
    fun approveCommandReproducesEveryFixture() {
        for (c in fixture.getJSONArray("command").objects()) {
            assertEquals(c.getString("name"), c.getString("output"), pairing.approveCommand(if (c.isNull("input")) null else c.getString("input")))
        }
    }

    @Test
    fun thePolicyCloseCodeMatchesTheGateway() {
        assertEquals(1008, pairing.policyCloseCode)
        assertEquals(fixture.getInt("policyCloseCode"), pairing.policyCloseCode)
    }

    @Test
    fun theObserverScriptIsTheRepositorysOneCopy() {
        val hook = specJson.getJSONArray("hook")
        assertEquals((0 until hook.length()).joinToString("\n") { hook.getString(it) }, pairing.observerScript)
        assertTrue(pairing.observerScript.contains("messageHandlers." + pairing.messageName))
        assertTrue("the script still gates which socket may be adopted", pairing.observerScript.contains("sessionEndpoint"))
    }

    @Test
    fun theCadenceIsTheSpecsNotThisClients() {
        val timing = specJson.getJSONObject("timing")
        assertEquals((timing.getDouble("retrySeconds") * 1000).toLong(), pairing.retryMillis)
        assertEquals((timing.getDouble("confirmSeconds") * 1000).toLong(), pairing.confirmMillis)
        assertTrue("the settle window is shorter than the retry beat", pairing.confirmMillis < pairing.retryMillis)
    }

    @Test
    fun anUntrustedReportIsNarrowedThroughTheContract() {
        assertEquals(Pairing.Refusal("not-paired", null), pairing.refusalFromReport("made-up", "-bad"))
        assertEquals(Pairing.Refusal("scope-upgrade", "req-1"), pairing.refusalFromReport("scope-upgrade", "req-1"))
    }

    // The live state, through a clock with no time in it.

    private fun pairedState(clock: TestScheduler, retries: MutableList<Int> = mutableListOf()): PairingState {
        lateinit var state: PairingState
        state = PairingState(pairing, clock, onRetry = { retries.add(state.retryTick) })
        return state
    }

    @Test
    fun anOpenWhilePairingIsUnconfirmedAndOnlyTheSettleWindowClearsIt() {
        val clock = TestScheduler()
        val state = pairedState(clock)
        state.connecting()
        state.closed(Pairing.Refusal("not-paired", "req-7f3a2b"))
        assertTrue(state.isPairing)
        assertEquals("openclaw devices approve req-7f3a2b", state.approveCommand)
        state.opened()
        assertTrue("an open under the screen holds it", state.isPairing)
        assertTrue("the settle window is armed at the spec's length", pairing.confirmMillis in clock.delays)
        clock.tick()
        assertEquals(Pairing.Phase.AUTHENTICATED, state.phase)
        assertNull(state.refusal)
        assertEquals("nothing is left running once the screen is down", 0, clock.armed)
    }

    @Test
    fun aPairingCloseAfterAnOpenCancelsTheSettleSoTheScreenNeverClears() {
        val clock = TestScheduler()
        val state = pairedState(clock)
        state.closed(Pairing.Refusal("not-paired", "req-1"))
        state.opened()
        state.closed(Pairing.Refusal("not-paired", "req-1"))
        assertFalse("the settle window went with the close", pairing.confirmMillis in clock.delays)
        clock.tick()
        assertTrue(state.isPairing)
    }

    @Test
    fun theRetryBeatReloadsOnTheSpecsCadenceWhileWaiting() {
        val clock = TestScheduler()
        val retries = mutableListOf<Int>()
        val state = pairedState(clock, retries)
        state.closed(Pairing.Refusal("not-paired", null))
        assertEquals(listOf(pairing.retryMillis), clock.delays)
        clock.tick()
        clock.tick()
        assertEquals(listOf(1, 2), retries)
        state.connecting()
        assertTrue("a retry connect holds the screen", state.isPairing)
        assertEquals("the beat keeps running through a retry", 1, clock.armed)
    }

    @Test
    fun aRevokedSessionPublishesTheSettingsRoute() {
        val state = pairedState(TestScheduler())
        state.connecting()
        state.opened()
        assertNull(state.route)
        state.closed(Pairing.Refusal("not-paired", "req-established-1"))
        assertEquals(pairing.routeSettingsGateways, state.route)
        state.connecting()
        assertEquals("a retry does not rewrite where the wait began", pairing.routeSettingsGateways, state.route)
    }

    @Test
    fun aLoadFailureIsFailedNotPairing() {
        val clock = TestScheduler()
        val state = pairedState(clock)
        state.closed(Pairing.Refusal("not-paired", null))
        state.failed()
        assertEquals(Pairing.Phase.FAILED, state.phase)
        assertEquals(0, clock.armed)
    }
}
