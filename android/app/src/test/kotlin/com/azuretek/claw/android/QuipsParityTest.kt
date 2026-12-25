package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Quips against core/quips.js: the same file, the same wrap, the same start. The cases
 * the iPhone's QuipsParityTests asserts on Quips.swift.
 */
class QuipsParityTest {
    private val spec = JSONObject(File("../../core", "spec/quips.json").readText())
    private val quips = Quips(spec)

    @Test
    fun readsTheSpec() {
        val list = spec.getJSONArray("quips")
        assertEquals((0 until list.length()).map { list.getString(it) }, quips.all)
        assertEquals(spec.getLong("rotateMs"), quips.rotateMs)
        assertFalse(quips.all.isEmpty())
    }

    @Test
    fun theQuipAtWrapsBothWaysLikeTheJS() {
        val n = quips.all.size
        assertEquals(quips.all[0], quips.quipAt(0.0))
        assertEquals("the list wraps rather than stopping", quips.all[0], quips.quipAt(n.toDouble()))
        assertEquals("a step is floored, as Math.floor does", quips.all[1], quips.quipAt(1.9))
        assertEquals("a negative index wraps from the end", quips.all[n - 1], quips.quipAt(0.0, offset = -1))
        assertEquals(quips.all[2], quips.lineAt(2 * quips.rotateMs + 1, 0))
        assertNull("an empty list has no line rather than a crash", Quips(JSONObject()).quipAt(3.0))
    }

    @Test
    fun startAtIsSeededLikeTheJS() {
        assertEquals(0, quips.startAt(0.0))
        assertEquals(quips.all.size - 1, quips.startAt(0.999999))
    }
}
