package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Opens the sealed notices core/test/push-notice.test.js and the iPhone's
 * SealedNoticeParityTests open (core/fixtures/push-notice.json), with this app's own
 * code, so the gateway's format is pinned by a third implementation and a notice that
 * does not open is refused here too rather than shown half-read.
 */
class SealedNoticeParityTest {
    private val fixture = JSONObject(File("../../core/fixtures/push-notice.json").readText())

    private fun optional(json: JSONObject, name: String): String? =
        if (json.has(name) && !json.isNull(name)) json.getString(name).ifEmpty { null } else null

    @Test
    fun everySealedCaseOpensToItsNotice() {
        val key = fixture.getString("key")
        val cases = fixture.getJSONArray("cases")
        assertTrue("the fixture has no cases, so this test would prove nothing", cases.length() > 0)
        var withSubtitle = 0
        var withThread = 0
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val expected = c.getJSONObject("notice")
            val notice = requireNotNull(SealedNotice.open(c.getString("sealed"), key)) { "$name: did not open" }
            assertEquals(name, expected.getString("category"), notice.category)
            assertEquals(name, expected.getString("title"), notice.title)
            assertEquals(name, optional(expected, "subtitle"), notice.subtitle)
            assertEquals(name, expected.getString("body"), notice.body)
            assertEquals(name, expected.getString("tag"), notice.tag)
            assertEquals(name, expected.getString("path"), notice.path)
            assertEquals(name, optional(expected, "sessionKey"), notice.sessionKey)
            assertEquals(name, optional(expected, "thread"), notice.thread)
            assertEquals(name, optional(expected, "interruption"), notice.interruption)
            assertEquals(name, Withdrawals.time(expected.opt("at")), notice.at)
            assertEquals(name, optional(expected, "thread") ?: optional(expected, "sessionKey") ?: notice.category, notice.threadKey)
            assertFalse("$name: a path is relative to the Control UI", notice.path.startsWith("/"))
            if (notice.subtitle != null) withSubtitle += 1
            if (notice.thread != null) withThread += 1
        }
        assertTrue("expected a case with a subtitle", withSubtitle > 0)
        assertTrue("expected a case without one, as an older gateway sends", withSubtitle < cases.length())
        assertTrue("expected a case naming its thread", withThread > 0)
        assertTrue("expected an older gateway's case, which names none", withThread < cases.length())
    }

    @Test
    fun aNoticeThatDoesNotOpenIsRefused() {
        val refused = fixture.getJSONArray("refused")
        assertTrue(refused.length() > 0)
        for (i in 0 until refused.length()) {
            val c = refused.getJSONObject(i)
            assertNull(c.getString("name"), SealedNotice.open(c.getString("sealed"), c.getString("key")))
        }
        assertNull("no key opens nothing", SealedNotice.open(fixture.getJSONArray("cases").getJSONObject(0).getString("sealed"), null))
    }

    @Test
    fun aVersionThisBuildDoesNotReadIsRefused() {
        assertNull(SealedNotice.parse("{\"v\":2,\"category\":\"c\",\"title\":\"t\",\"body\":\"b\",\"tag\":\"g\",\"path\":\"p\"}"))
        assertNull("a notice missing its path is refused", SealedNotice.parse("{\"v\":1,\"category\":\"c\",\"title\":\"t\",\"body\":\"b\",\"tag\":\"g\"}"))
        assertNull("a clear notice is not an alert", SealedNotice.parse("{\"v\":1,\"kind\":\"clear\",\"thread\":\"agent:main:dashboard:session-a\"}"))
    }
}
