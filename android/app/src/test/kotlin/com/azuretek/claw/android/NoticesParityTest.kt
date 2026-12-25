package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The keyed notice store and sentence() against core/fixtures/notices.json, the cases
 * core/test/fixtures.test.js asserts on core/notices.js and NoticesParityTests.swift on
 * the iPhone, with the tones and their rank read from core/spec/notices.json.
 */
class NoticesParityTest {
    private val core = File("../../core")
    private val spec = JSONObject(File(core, "spec/notices.json").readText())
    private val fixture = JSONObject(File(core, "fixtures/notices.json").readText())

    @Test
    fun theTonesAndTheirRankAreTheSpecs() {
        val store = NoticeStore(spec)
        val tones = fixture.getJSONObject("tones")
        for (key in tones.keys()) assertEquals(tones.getString(key), store.tones[key])
        val rank = fixture.getJSONObject("rank")
        for (key in rank.keys()) assertEquals(rank.getInt(key), store.rank[key])
    }

    @Test
    fun sentenceReproducesEveryFixture() {
        val cases = fixture.getJSONArray("sentence")
        assertTrue(cases.length() >= 10)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val input = if (c.isNull("input")) null else c.get("input").toString()
            assertEquals(c.opt("input").toString(), c.getString("output"), NoticeStore.sentence(input))
        }
    }

    @Test
    fun storeReproducesEveryFixture() {
        val cases = fixture.getJSONArray("store")
        assertTrue(cases.length() >= 15)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val store = NoticeStore(spec)
            val ops = c.getJSONArray("ops")
            val returns = c.getJSONArray("returns")
            for (j in 0 until ops.length()) {
                val op = ops.getJSONObject(j)
                val got = when (op.getString("op")) {
                    "set" -> {
                        val n = op.getJSONObject("notice")
                        val action = n.optJSONObject("action")?.let { NoticeAction(it.getString("label"), it.getString("command")) }
                        store.set(
                            op.getString("id"),
                            n.getString("message"),
                            tone = n.optString("tone", store.error),
                            detail = if (n.has("detail") && !n.isNull("detail")) n.getString("detail") else null,
                            dismissible = n.optBoolean("dismissible", true),
                            dismissClears = n.optBoolean("dismissClears", false),
                            action = action,
                            progress = if (n.has("progress") && !n.isNull("progress")) n.getDouble("progress") else null,
                            announce = op.optBoolean("announce", false),
                        )
                    }
                    "markRead" -> store.markRead(op.getString("id"))
                    "markAllRead" -> store.markAllRead()
                    "dismiss" -> store.dismiss(op.getString("id"))
                    "clear" -> store.clear(op.getString("id"))
                    else -> throw AssertionError(name + ": unknown op " + op.getString("op"))
                }
                assertEquals("$name: op $j", returns.getBoolean(j), got)
            }
            val expect = c.getJSONObject("expect")
            assertEquals("$name: size", expect.getInt("size"), store.size)
            val list = expect.getJSONArray("list").let { l -> (0 until l.length()).map { l.getString(it) } }
            assertEquals("$name: list", list, store.list().map { it.id })
            val unread = expect.getJSONArray("unread").let { l -> (0 until l.length()).map { l.getString(it) } }
            assertEquals("$name: unread", unread, store.unread().map { it.id })
            val notices = expect.getJSONObject("notice")
            for (id in notices.keys()) {
                val want = notices.getJSONObject(id)
                val have = store.get(id)!!.toJson()
                for (key in want.keys()) {
                    val w = want.get(key)
                    val h = have.get(key)
                    if (w is Number && h is Number) assertEquals("$name: $id.$key", w.toDouble(), h.toDouble(), 0.0)
                    else assertEquals("$name: $id.$key", w.toString(), h.toString())
                }
            }
        }
    }
}
