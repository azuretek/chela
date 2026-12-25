package com.azuretek.claw.android

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The five per-session attention rules on Android (issue 212), against the cases every
 * shell proves: core/fixtures/attention.json. Each rule is its own test, named in
 * core/spec/platforms.json, so a rule that loses its proof here is named by the guard.
 * The instrumented AttentionNotificationTest posts and cancels real notifications by
 * the same rules on a device.
 */
class AttentionParityTest {
    private val fixture = JSONObject(File("../../core/fixtures/attention.json").readText())
    private val spec = JSONObject(File("../../core/spec/attention.json").readText())

    private fun cases(group: String, rule: Int): List<JSONObject> {
        val list = fixture.getJSONArray(group)
        return (0 until list.length()).map { list.getJSONObject(it) }.filter { it.getInt("rule") == rule }
    }

    private fun strings(list: JSONArray): List<String> = (0 until list.length()).map { list.getString(it) }

    private fun delivered(list: JSONArray): List<Attention.Delivered> =
        (0 until list.length()).map { list.getJSONObject(it) }.map { Attention.Delivered(it.getString("id"), it.getString("thread")) }

    private fun presentation(rule: Int) {
        val cases = cases("presentation", rule)
        assertFalse("rule $rule has cases", cases.isEmpty())
        for (c in cases) {
            val name = c.getString("name")
            val view = c.optJSONObject("view")
            val inFront = view?.optBoolean("visible") ?: false
            assertEquals(name, c.getBoolean("system"), Attention.showsSystemNotification(inFront))
            val about = if (c.isNull("about")) "human-mentioned" else c.getString("about")
            val cleared = Attention.cleared(listOf(Attention.Delivered("n1", about)), Attention.Report.from(view))
            assertEquals("$name: the report clears the session exactly when it shows it in front", c.getBoolean("clears"), cleared.isNotEmpty())
        }
    }

    private fun clearing(rule: Int) {
        val cases = cases("clearing", rule)
        assertFalse("rule $rule has clearing cases", cases.isEmpty())
        for (c in cases) {
            val shown = delivered(c.getJSONArray("delivered"))
            val cleared = Attention.cleared(shown, Attention.Report.from(c.getJSONObject("report")))
            assertEquals(c.getString("name"), strings(c.getJSONArray("remaining")), shown.map { it.id }.filter { it !in cleared })
        }
    }

    @Test
    fun rule1ViewingASessionAtItsLatestShowsNothingAndClearsIt() {
        presentation(1)
        clearing(1)
    }

    @Test
    fun rule2ViewingASessionScrolledUpShowsNothingAndClearsIt() {
        presentation(2)
        clearing(2)
    }

    @Test
    fun rule3AnotherSessionInFrontShowsNothingAndClearsOnlyItsOwn() {
        presentation(3)
        clearing(3)
    }

    @Test
    fun rule4TheAppNotInFrontShowsTheNotificationAndClearsNothing() {
        presentation(4)
        clearing(4)
    }

    @Test
    fun rule5OneThreadPerSessionReplacedAndBlockingAlertsOnHighChannels() {
        for (c in cases("threads", 5)) {
            val name = c.getString("name")
            val n = c.getJSONObject("notice")
            fun opt(key: String) = if (n.isNull(key)) null else n.getString(key)
            val notice = SealedNotice(1, n.getString("category"), "t", null, "b", "g", "p", opt("sessionKey"), opt("thread"), opt("interruption"))
            assertEquals(name, c.getString("thread"), notice.threadKey)
            assertEquals(name, c.getBoolean("timeSensitive"), notice.timeSensitive)
            assertEquals("$name: a time-sensitive alert goes on a channel of high importance", c.getBoolean("timeSensitive"), Attention.channel(notice.category, notice.timeSensitive).high)
        }
        for (c in cases("replacing", 5)) {
            assertEquals(c.getString("name"), strings(c.getJSONArray("shown")), Attention.replaced(delivered(c.getJSONArray("arrivals"))))
        }
        assertEquals("every channel is its own", Attention.channels.size, Attention.channels.map { it.id }.toSet().size)
    }

    @Test
    fun theSpecsObserverAndFlagAreWhatTheAppReads() {
        val read = Attention.Spec(spec)
        assertEquals(spec.getString("observerScript"), read.observerScript)
        assertTrue("the observer posts to the handler the app listens on", read.observerScript.contains("handlers." + read.messageName))
        assertTrue("every shell asks for clear notices, which the relay sends as a silent push", read.acceptsClear)
        assertTrue("the observer adds accepts by the same flag", read.observerScript.contains("var ACCEPTS_CLEAR = " + read.acceptsClear + ";"))
        assertEquals(spec.getString("timeSensitive"), Attention.TIME_SENSITIVE)
        assertEquals(strings(spec.getJSONArray("blockingCategories")).toSet(), Attention.BLOCKING)
    }
}
