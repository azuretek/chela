package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Opens the sealed clear notices core/test/push-clear.test.js and the iPhone's
 * PushClearParityTests open (core/fixtures/push-clear.json), with this app's own code
 * (issue 212): each clear names its thread and removes that thread's notifications and
 * no others, an alert is never taken for a clear, and a clear that does not open, is
 * another version or names no thread is refused. The instrumented
 * AttentionNotificationTest cancels a real notification by the same rule.
 */
class PushClearParityTest {
    private val fixture = JSONObject(File("../../core/fixtures/push-clear.json").readText())

    @Test
    fun everyClearRemovesItsThreadAndNothingElse() {
        val key = fixture.getString("key")
        val cases = fixture.getJSONArray("cases")
        assertFalse("the fixture has no clear cases", cases.length() == 0)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val thread = SealedClear.thread(c.getString("sealed"), key)
            assertEquals(name, c.getString("thread"), thread)
            val delivered = c.getJSONArray("delivered").let { d -> (0 until d.length()).map { d.getJSONObject(it) } }
                .map { Attention.Delivered(it.getString("id"), it.getString("thread")) }
            val cleared = Attention.cleared(delivered, thread!!)
            val remaining = c.getJSONArray("remaining").let { r -> (0 until r.length()).map { r.getString(it) } }
            assertEquals(name, remaining, delivered.map { it.id }.filter { it !in cleared })
        }
    }

    @Test
    fun anAlertIsNotAClearAndABadClearIsRefused() {
        val key = fixture.getString("key")
        val alert = fixture.getJSONObject("alert").getString("sealed")
        assertNotNull("the alert opens, as an alert", SealedNotice.open(alert, key))
        assertNull("an alert is not a clear", SealedClear.thread(alert, key))
        val refused = fixture.getJSONArray("refused")
        for (i in 0 until refused.length()) {
            val r = refused.getJSONObject(i)
            assertNull(r.getString("name"), SealedClear.thread(r.getString("sealed"), key))
            assertNull(r.getString("name") + ": nor is it an alert", SealedNotice.open(r.getString("sealed"), key))
        }
    }
}
