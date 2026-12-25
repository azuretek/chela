package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The token stylesheet against core/spec/tokens.json, the file core/test/motion.test.js
 * and NoticeTokensParityTests.swift read, and against the shape rootCss() in
 * core/tokens.js writes.
 */
class TokenCssParityTest {
    private val core = File("../../core")
    private val spec = JSONObject(File(core, "spec/tokens.json").readText())
    private val css = TokenCss(spec)

    @Test
    fun thePaletteMirrorsTheSpecInBothModes() {
        for (mode in listOf("dark", "light")) {
            val declared = css.declarations(mode).toMap()
            val palette = spec.getJSONObject("css").getJSONObject(mode)
            for (name in palette.keys()) assertEquals("$mode $name", palette.getString(name), declared[name])
            val shape = spec.getJSONObject("shape")
            for (name in shape.keys()) assertEquals("$mode $name", shape.getString(name), declared[name])
            val tone = spec.getJSONObject("tone")
            for (t in tone.keys()) {
                assertEquals("var(" + tone.getJSONObject(t).getString("edge") + ")", declared["--notice-tone-$t-edge"])
                assertEquals("var(" + tone.getJSONObject(t).getString("tint") + ")", declared["--notice-tone-$t-tint"])
            }
            assertEquals("var(" + spec.getJSONObject("card").getString("surface") + ")", declared["--notice-surface"])
            assertEquals(spec.getJSONObject("card").getString("maxWidth"), declared["--notice-max-width"])
            assertEquals("a nested group is not a property", null, declared["--notice-phone"])
        }
    }

    @Test
    fun everyPropertyFamilyRootCssWritesIsWrittenHere() {
        // The families the desktop's own builder writes, read from its source.
        val source = File(core, "tokens.js").readText()
        val body = source.substring(source.indexOf("export function rootCss("), source.indexOf("export function stylesheet("))
        val families = Regex("lines\\.push\\(\\`  (--[a-z-]+?)(?:\\$\\{|:)").findAll(body).map { it.groupValues[1] }.toSet()
        assertTrue("found the families: $families", families.size >= 6)
        val written = css.declarations("dark").map { it.first }
        for (family in families) assertTrue("nothing here writes $family", written.any { it.startsWith(family) })
        val sheet = css.stylesheet()
        assertTrue(sheet.contains("@media (prefers-color-scheme: light)"))
        assertTrue("every declaration wins over a page default, as the desktop's does", sheet.lines().filter { it.trim().startsWith("--") }.all { it.trim().endsWith(" !important;") })
    }
}
