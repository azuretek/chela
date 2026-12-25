package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The connection reducer, the row's words and the failure sentence against
 * core/fixtures/connection.json, the cases core/test/fixtures.test.js asserts on
 * core/connection.js and ConnectionStateTests.swift on the iPhone, with the phase names,
 * the pending copy and the hints read from core/spec/connection.json.
 */
class ConnectionParityTest {
    private val core = File("../../core")
    private val spec = JSONObject(File(core, "spec/connection.json").readText())
    private val fixture = JSONObject(File(core, "fixtures/connection.json").readText())
    private val connection = Connection(spec)

    private fun phase(name: String): Connection.Phase? = connection.phase(name)

    @Test
    fun nextPhaseReproducesEveryFixture() {
        val cases = fixture.getJSONArray("phase")
        assertTrue(cases.length() >= 10)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val from = phase(c.getString("from"))!!
            val next = connection.nextPhase(from, connection.event(c.getJSONObject("event").getString("type")))
            assertEquals(c.getString("name"), c.getString("to"), connection.name(next))
        }
        val sequences = fixture.getJSONArray("sequence")
        for (i in 0 until sequences.length()) {
            val c = sequences.getJSONObject(i)
            var now = phase(c.getString("from"))!!
            val events = c.getJSONArray("events")
            val phases = c.getJSONArray("phases")
            val never = c.getJSONArray("never").let { n -> (0 until n.length()).map { n.getString(it) } }
            for (j in 0 until events.length()) {
                now = connection.nextPhase(now, connection.event(events.getJSONObject(j).getString("type")))
                assertEquals(c.getString("name") + " step " + j, phases.getString(j), connection.name(now))
                assertTrue(c.getString("name") + ": reached " + connection.name(now), connection.name(now) !in never)
            }
        }
    }

    @Test
    fun statusReproducesEveryFixture() {
        val cases = fixture.getJSONArray("status")
        assertTrue(cases.length() >= 16)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val input = c.getJSONObject("input")
            val offer = input.optJSONObject("certOffer")
            val status = connection.status(input.getBoolean("isActive"), phase(input.getString("phase")), offer?.getBoolean("changed"))
            val out = c.getJSONObject("output")
            val where = input.toString()
            assertEquals(where, out.getString("tone"), status.tone)
            assertEquals(where, out.getString("label"), status.label)
            assertEquals(where, if (out.isNull("detail")) null else out.getString("detail"), status.detail)
        }
    }

    @Test
    fun reasonReproducesEveryFixture() {
        val cases = fixture.getJSONArray("reason")
        assertTrue(cases.length() >= 12)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val error = c.getJSONObject("input").optJSONObject("error")
            val failure = error?.let { Connection.Failure(if (it.has("code")) it.getInt("code") else null, if (it.has("description")) it.getString("description") else null) }
            assertEquals(c.getJSONObject("input").toString(), c.getString("output"), connection.reason(failure))
        }
    }

    @Test
    fun thePendingCopyMirrorsTheSpec() {
        assertEquals(spec.getString("pendingLabel"), connection.pendingLabel)
        assertEquals(spec.getString("pendingDetail"), connection.pendingDetail)
        val phases = spec.getJSONObject("phases")
        for (p in Connection.Phase.values()) assertEquals(phases.getString(p.name.lowercase()), connection.name(p))
    }

    @Test
    fun aWebViewFailureIsReadBackToTheNetCodeTheHintsAreKeyedBy() {
        assertEquals(-105, Connection.netCode("net::ERR_NAME_NOT_RESOLVED"))
        assertEquals(spec.getInt("errAborted"), Connection.netCode("net::ERR_ABORTED"))
        assertEquals(null, Connection.netCode("something else"))
        val sentence = connection.reason(Connection.Failure(Connection.netCode("net::ERR_CONNECTION_REFUSED"), "net::ERR_CONNECTION_REFUSED"))
        assertEquals(spec.getJSONObject("hints").getString("-102") + " (net::ERR_CONNECTION_REFUSED)", sentence)
    }
}
