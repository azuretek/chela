package com.azuretek.claw.android

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Catching up on withdrawn notifications on Android, against the cases every platform
 * proves (core/fixtures/withdrawals.json) and the spec the app bundles
 * (core/spec/attention.json, withdrawals): which delivered notifications a page
 * removes (by Gateway time), what one answer does, a whole catch-up through [CatchUp]
 * step by step on a clock the steps move, and the statement the page is asked with.
 * core/test/withdrawals.test.js holds the script itself.
 */
class WithdrawalsParityTest {
    private val fixture = JSONObject(File("../../core/fixtures/withdrawals.json").readText())
    private val spec = Withdrawals.Spec.from(JSONObject(File("../../core/spec/attention.json").readText()))
    private val origin = "https://gw.example"

    private fun objects(list: JSONArray): List<JSONObject> = (0 until list.length()).map { list.getJSONObject(it) }

    private fun strings(list: JSONArray): List<String> = (0 until list.length()).map { list.getString(it) }

    private fun text(json: JSONObject, key: String): String? = if (json.isNull(key)) null else json.getString(key)

    private fun delivered(list: JSONArray): List<Withdrawals.Delivered> =
        objects(list).map { Withdrawals.Delivered(it.getString("id"), text(it, "thread"), text(it, "tag"), Withdrawals.time(it.opt("at"))) }

    private fun withdrawals(list: JSONArray): List<Withdrawals.Withdrawal> =
        objects(list).map { Withdrawals.Withdrawal(it.getString("thread"), strings(it.getJSONArray("tags")), Withdrawals.time(it.opt("at"))) }

    private fun mark(value: Any?): Withdrawals.Mark? =
        (value as? JSONObject)?.let { Withdrawals.Mark(it.getString("cursor"), it.optString("who", "")) }

    private class Store(initial: Withdrawals.Mark?, origin: String) : CursorStore {
        val marks = mutableMapOf<String, Withdrawals.Mark>().apply { if (initial != null) put(origin, initial) }

        override fun get(origin: String): Withdrawals.Mark? = marks[origin]

        override fun set(origin: String, mark: Withdrawals.Mark) {
            marks[origin] = mark
        }

        override fun clear(origin: String) {
            marks.remove(origin)
        }
    }

    @Test
    fun theSpecPinsTheContract() {
        assertEquals("attention.withdrawals.since", spec.method)
        assertEquals(fixture.getInt("maxRounds"), spec.maxRounds)
        assertEquals(fixture.getLong("flightMs"), spec.flightMs)
        assertEquals(setOf("UNAVAILABLE", "TIMEOUT"), spec.retryCodes)
        assertTrue("the script posts to the spec's handler", spec.script.contains("handlers." + spec.messageName))
        assertTrue("the script asks the spec's method", spec.script.contains("'" + spec.method + "'"))
    }

    @Test
    fun aNotificationGoesWhenItsThreadOrItsTagWasWithdrawnNoEarlierThanItWasSent() {
        val cases = objects(fixture.getJSONArray("matching"))
        assertTrue(cases.size >= 11)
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
                is Withdrawals.Reply.Trigger -> "trigger"
                null -> null
            }
            val who = when (reply) {
                is Withdrawals.Reply.Page -> reply.who
                is Withdrawals.Reply.Error -> reply.who
                else -> null
            }
            assertEquals(name, text(c, "kind"), kind)
            assertEquals("$name: who", text(c, "who"), who)
            assertEquals(name, withdrawals(c.getJSONArray("withdrawals")), (reply as? Withdrawals.Reply.Page)?.withdrawals ?: emptyList<Withdrawals.Withdrawal>())
            val step = Withdrawals.step(reply, c.getInt("round"), fixture.getInt("maxRounds"))
            assertEquals(name, Withdrawals.Step(text(c, "store"), text(c, "again"), c.getBoolean("stop")), step)
        }
    }

    @Test
    fun everyCatchUpPagesThroughKeepsOneCallInFlightAndFollowsTheSignedInProfile() {
        val sessions = objects(fixture.getJSONArray("sessions"))
        assertTrue(sessions.size >= 12)
        for (c in sessions) {
            val name = c.getString("name")
            val store = Store(mark(c.opt("stored")), origin)
            var shown = delivered(c.getJSONArray("delivered"))
            val asks = mutableListOf<Withdrawals.Mark>()
            var clock = 1_000L
            val catchUp = CatchUp(
                spec,
                store,
                delivered = { shown },
                remove = { ids -> shown = shown.filter { it.id !in ids } },
                ask = { at, cursor, who -> assertEquals(origin, at); asks.add(Withdrawals.Mark(cursor, who)) },
                stopped = mutableSetOf(),
                now = { clock },
            )
            for (s in objects(c.getJSONArray("steps"))) {
                when {
                    s.optBoolean("begin") -> catchUp.begin(origin)
                    s.has("message") -> catchUp.receive(origin, s.getJSONObject("message"))
                    s.has("advance") -> clock += s.getLong("advance")
                }
            }
            assertEquals("$name: asks", objects(c.getJSONArray("asks")).map { mark(it) }, asks)
            assertEquals("$name: stored", mark(c.opt("storedAfter")), store.get(origin))
            assertEquals("$name: remaining", strings(c.getJSONArray("remaining")), shown.map { it.id })
            assertEquals("$name: in flight", c.getBoolean("inFlight"), catchUp.inFlight(origin))
        }
    }

    @Test
    fun theCursorIsStoredOnlyOnceItsPageWasApplied() {
        val order = mutableListOf<String>()
        val store = object : CursorStore {
            override fun get(origin: String): Withdrawals.Mark? = null

            override fun set(origin: String, mark: Withdrawals.Mark) {
                order.add("store " + mark.cursor)
            }

            override fun clear(origin: String) {
                order.add("clear")
            }
        }
        val catchUp = CatchUp(
            spec,
            store,
            { order.add("delivered"); listOf(Withdrawals.Delivered("n1", "t-a", null, 1.0)) },
            { ids -> order.add("remove " + ids.joinToString(",")) },
            { _, _, _ -> },
            mutableSetOf(),
        )
        catchUp.begin(origin)
        val page = JSONObject().put("type", "page").put("asked", "").put("who", "")
            .put("payload", JSONObject().put("withdrawals", JSONArray().put(JSONObject().put("thread", "t-a").put("tags", JSONArray()).put("at", 2))).put("cursor", "c1").put("complete", true))
        catchUp.receive(origin, page)
        assertEquals(listOf("delivered", "remove n1", "store c1"), order)
    }

    @Test
    fun aCatchUpStopsAtMaxRoundsWhenTheGatewayNeverSaysComplete() {
        val asks = mutableListOf<String>()
        val catchUp = CatchUp(spec, Store(null, origin), { emptyList() }, {}, { _, cursor, _ -> asks.add(cursor) }, mutableSetOf())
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
    fun theStatementIsTheGlobalCalledWithTheQuotedCursorAndWho() {
        for (c in objects(fixture.getJSONArray("statements"))) {
            assertEquals(c.getString("statement"), spec.statement(c.getString("cursor"), c.getString("who")))
        }
    }
}
