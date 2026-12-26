package com.azuretek.claw.android

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Catching up on withdrawn notifications on Android, against the cases every platform
 * proves (core/fixtures/withdrawals.json) and the spec the app bundles
 * (core/spec/attention.json, withdrawals): which delivered notifications a page
 * removes, what one answer does, a whole catch-up through [CatchUp], and the statement
 * the page is asked with. core/test/withdrawals.test.js holds the script itself.
 */
class WithdrawalsParityTest {
    private val fixture = JSONObject(File("../../core/fixtures/withdrawals.json").readText())
    private val spec = Withdrawals.Spec.from(JSONObject(File("../../core/spec/attention.json").readText()))
    private val origin = "https://gw.example"

    private fun objects(list: JSONArray): List<JSONObject> = (0 until list.length()).map { list.getJSONObject(it) }

    private fun strings(list: JSONArray): List<String> = (0 until list.length()).map { list.getString(it) }

    private fun text(json: JSONObject, key: String): String? = if (json.isNull(key)) null else json.getString(key)

    private fun delivered(list: JSONArray): List<Withdrawals.Delivered> =
        objects(list).map { Withdrawals.Delivered(it.getString("id"), text(it, "thread"), text(it, "tag")) }

    private fun withdrawals(list: JSONArray): List<Withdrawals.Withdrawal> =
        objects(list).map { Withdrawals.Withdrawal(it.getString("thread"), strings(it.getJSONArray("tags"))) }

    private class Store(initial: String?, origin: String) : CursorStore {
        val cursors = mutableMapOf<String, String>().apply { if (initial != null) put(origin, initial) }

        override fun get(origin: String): String? = cursors[origin]

        override fun set(origin: String, cursor: String) {
            cursors[origin] = cursor
        }
    }

    @Test
    fun theSpecPinsTheContract() {
        assertEquals("attention.withdrawals.since", spec.method)
        assertEquals(fixture.getInt("maxRounds"), spec.maxRounds)
        assertEquals(setOf("UNAVAILABLE", "TIMEOUT"), spec.retryCodes)
        assertTrue("the script posts to the spec's handler", spec.script.contains("handlers." + spec.messageName))
        assertTrue("the script asks the spec's method", spec.script.contains("'" + spec.method + "'"))
    }

    @Test
    fun aNotificationGoesWhenItsThreadOrItsTagWasWithdrawn() {
        val cases = objects(fixture.getJSONArray("matching"))
        assertTrue(cases.size >= 5)
        for (c in cases) {
            val shown = delivered(c.getJSONArray("delivered"))
            val gone = Withdrawals.withdrawn(shown, withdrawals(c.getJSONArray("withdrawals")))
            assertEquals(c.getString("name"), strings(c.getJSONArray("remaining")), shown.map { it.id }.filter { it !in gone })
        }
    }

    @Test
    fun everyAnswerStoresAsksAndStopsAsItsCaseSays() {
        for (c in objects(fixture.getJSONArray("replies"))) {
            val name = c.getString("name")
            val reply = Withdrawals.read(c.getJSONObject("reply"), spec.retryCodes)
            val kind = when (reply) {
                is Withdrawals.Reply.Page -> "page"
                is Withdrawals.Reply.Error -> "error"
                null -> null
            }
            assertEquals(name, text(c, "kind"), kind)
            assertEquals(name, withdrawals(c.getJSONArray("withdrawals")), (reply as? Withdrawals.Reply.Page)?.withdrawals ?: emptyList<Withdrawals.Withdrawal>())
            val step = Withdrawals.step(reply, c.getInt("round"), fixture.getInt("maxRounds"))
            assertEquals(name, Withdrawals.Step(text(c, "store"), text(c, "again"), c.getBoolean("stop")), step)
        }
    }

    @Test
    fun everyCatchUpPagesThroughAndAnOriginThatRefusedIsAskedNoMore() {
        val sessions = objects(fixture.getJSONArray("sessions"))
        assertFalse(sessions.isEmpty())
        for (c in sessions) {
            val name = c.getString("name")
            val store = Store(text(c, "stored"), origin)
            var shown = delivered(c.getJSONArray("delivered"))
            val asks = mutableListOf<String>()
            val catchUp = CatchUp(
                spec,
                store,
                delivered = { shown },
                remove = { ids -> shown = shown.filter { it.id !in ids } },
                ask = { at, cursor -> assertEquals(origin, at); asks.add(cursor) },
                stopped = mutableSetOf(),
            )
            catchUp.begin(origin)
            for (r in objects(c.getJSONArray("replies"))) catchUp.receive(origin, r)
            assertEquals("$name: asks", strings(c.getJSONArray("asks")), asks)
            assertEquals("$name: stored", text(c, "storedAfter"), store.get(origin))
            assertEquals("$name: remaining", strings(c.getJSONArray("remaining")), shown.map { it.id })
            asks.clear()
            catchUp.begin(origin)
            assertEquals("$name: next resume", strings(c.getJSONArray("next")), asks)
        }
    }

    @Test
    fun aCatchUpStopsAtMaxRoundsWhenTheGatewayNeverSaysComplete() {
        val asks = mutableListOf<String>()
        val catchUp = CatchUp(spec, Store(null, origin), { emptyList() }, {}, { _, cursor -> asks.add(cursor) }, mutableSetOf())
        catchUp.begin(origin)
        var n = 0
        while (asks.size > n && n < 100) {
            val asked = asks[n]
            n += 1
            val body = JSONObject().put("type", "page").put("asked", asked)
                .put("payload", JSONObject().put("withdrawals", JSONArray()).put("cursor", "c$n").put("complete", false))
            catchUp.receive(origin, body)
        }
        assertEquals(spec.maxRounds, asks.size)
    }

    @Test
    fun theStatementIsTheGlobalCalledWithTheQuotedCursor() {
        for (c in objects(fixture.getJSONArray("statements"))) {
            assertEquals(c.getString("statement"), spec.statement(c.getString("cursor")))
        }
    }
}
