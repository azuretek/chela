package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The banner's shared facts against core/spec/banner.json, the file
 * core/test/banner-spec.test.js and BannerSpecParityTests.swift read. This client hosts
 * the desktop's own banner and sweep pages, so what it must get right is what it hands
 * them and the two rules a host decides alone.
 */
class BannerSpecParityTest {
    private val core = File("../../core")
    private val spec = JSONObject(File(core, "spec/banner.json").readText())
    private val banner = BannerSpec(spec)

    private fun notice(dismissible: Boolean = true, dismissClears: Boolean = false, read: Boolean = false) =
        Notice("n", "error", "Down", null, dismissible, dismissClears, null, null, read, 0)

    @Test
    fun theControlsAndTheirWordsAreTheSpecs() {
        val controls = spec.getJSONObject("card").getJSONArray("controls")
        assertEquals((0 until controls.length()).map { controls.getString(it) }, banner.controls)
        val dismiss = spec.getJSONObject("dismiss")
        assertEquals(dismiss.getJSONObject("read").getString("label") to dismiss.getJSONObject("read").getString("tooltip"), banner.dismissCopy(notice()))
        assertEquals(dismiss.getJSONObject("clears").getString("label"), banner.dismissCopy(notice(dismissClears = true))!!.first)
        assertNull("a card that cannot be dismissed offers no X", banner.dismissCopy(notice(dismissible = false)))
        val tones = spec.getJSONObject("toneIcon")
        for (tone in tones.keys()) assertEquals(tones.getString(tone), banner.toneIcon(tone))
    }

    @Test
    fun thePagesAreHandedWhatTheDesktopHandsThem() {
        // forPages() in core/banner.js is the desktop's answer to the same question.
        val module = File(core, "banner.js").readText()
        val body = module.substring(module.indexOf("export function forPages()"))
        val keys = Regex("^\\s+(\\w+): spec\\.", RegexOption.MULTILINE).findAll(body.substring(0, body.indexOf("}));"))).map { it.groupValues[1] }.toList()
        assertEquals(keys, BannerSpec.PAGE_KEYS)
        val pages = banner.forPages()
        for (key in keys) assertEquals(key, spec.get(key).toString(), pages.get(key).toString())
        assertFalse("the pages get the page half only", pages.has("why"))
    }

    @Test
    fun theSweepIsOfferedWheneverAnythingIsUnread() {
        assertFalse(banner.sweepWanted(emptyList()))
        assertTrue("a card that refuses the X still counts", banner.sweepWanted(listOf(notice(dismissible = false))))
        assertEquals("anyUnread", spec.getJSONObject("sweep").getString("shownWhen"))
    }
}
