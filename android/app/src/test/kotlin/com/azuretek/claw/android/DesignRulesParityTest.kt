package com.azuretek.claw.android

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The design rules of core/ui/CONVENTIONS.md held on the JVM, the half a source and the
 * shared files can prove. The half only a device can prove is DesignRulesTest, which the
 * Android leg runs on its emulator.
 */
class DesignRulesParityTest {
    private val core = File("../../core")
    private val main = File("src/main/kotlin/com/azuretek/claw/android")

    private fun source(name: String): String = File(main, name).readText()

    /**
     * The third rule: the surfaces that appear on their own (the notice bar, its sweep and
     * the loading cover) never ask for the keyboard, and the pages they host carry no
     * autofocus. The same guard the iPhone's NoticeLayerTests and the desktop's
     * focus-rule.test.js keep; DesignRulesTest proves the caret survives them on a device.
     */
    @Test
    fun theSurfacesThatAppearOnTheirOwnNeverAskForTheKeyboard() {
        for (name in listOf("NoticeLayer.kt", "LoadingCover.kt", "SharedPage.kt")) {
            val text = source(name)
            assertFalse("$name asks for focus, which a surface nobody opened may not do", Regex("""requestFocus\s*\(|\.focus\(\)""").containsMatchIn(text))
        }
        for (page in listOf("banner.html", "sweep.html", "loading.html")) {
            assertFalse("$page carries an autofocus", File(core, "ui/$page").readText().contains("autofocus", ignoreCase = true))
        }
    }

    /**
     * The sixth rule: no client draws an appearance control, and this one keeps no
     * appearance of its own to disagree with the page's. Its surfaces are drawn in the
     * mode the page resolved (Appearance, held by AppearanceParityTest and on a device by
     * HostedPageTest.settingsIsDrawnInTheAppearanceThePageResolved).
     */
    @Test
    fun thisClientKeepsNoAppearanceOfItsOwn() {
        val settings = JSONObject(File(core, "spec/settings.json").readText()).getJSONArray("settings")
        for (i in 0 until settings.length()) assertEquals("the spec declares an appearance setting", false, settings.getJSONObject(i).optString("id") == "appearance")
        for (name in listOf("SettingsHost.kt", "GatewayStore.kt", "ConfigModel.kt")) {
            assertFalse("$name stores or hands over an appearance of this client's own", source(name).contains("appearance", ignoreCase = true))
        }
    }

    /**
     * The eighth rule: the floor the shared pages hold a transient for is the token spec's
     * motion.minVisibleMs, a real dwell longer than the longest animation token. This
     * client ships core/ui/ui.css unchanged, and ui/surface.js reads the floor off it as
     * --motion-min-visible, so that declaration is the one this client's pages hold.
     */
    @Test
    fun theFloorThePagesHoldIsTheSpecsAndARealDwell() {
        val spec = JSONObject(File(core, "spec/tokens.json").readText())
        val floor = spec.getJSONObject("motion").getInt("minVisibleMs")
        val css = File(core, "ui/ui.css").readText()
        val declared = Regex("""--motion-min-visible:\s*(\d+)ms""").find(css)?.groupValues?.get(1)?.toInt()
        assertEquals("the stylesheet this client ships declares a different floor from the spec's", floor, declared)
        val normal = Regex("""--duration-normal:\s*(\d+)ms""").find(css)?.groupValues?.get(1)?.toInt() ?: 0
        assertTrue("the floor is not longer than --duration-normal", floor > normal)
        assertTrue("the floor is below the span of a glance that reads a short sentence", floor >= 400)
    }

    /**
     * The seventh rule: the strips take the three channels the page reported, held to the
     * byte range, and nothing else; and their icons stay readable on that colour.
     */
    @Test
    fun theStripsTakeTheChannelsThePageReported() {
        assertEquals(StripColour.argb(29, 34, 48), StripColour.parse(JSONArray("[29, 34, 48]")))
        assertEquals(0xFF1D2230.toInt(), StripColour.parse(JSONArray("[29, 34, 48]")))
        assertNull("a channel out of range is no colour", StripColour.parse(JSONArray("[29, 34, 300]")))
        assertNull("two channels are no colour", StripColour.parse(JSONArray("[29, 34]")))
        assertNull("a word is no colour", StripColour.parse(JSONArray("[\"red\", 34, 48]")))
        assertNull(StripColour.parse("rgb(29, 34, 48)"))
        assertNull(StripColour.parse(null))
        assertTrue("a cream page needs dark icons", StripColour.isLight(StripColour.argb(0xf2, 0xed, 0xe4)))
        assertFalse("a dark page needs light icons", StripColour.isLight(StripColour.argb(29, 34, 48)))
    }

    /** The relay reads what the page computes, converts it, and is woken by every way a theme moves without a navigation. */
    @Test
    fun theRelayReadsTheComputedBackgroundAndWatchesEveryWayItMoves() {
        val script = StripColour.script
        assertTrue("the background is read through var(--bg) on a probe", script.contains("background-color:var(--bg)"))
        assertTrue("the computed value is converted to sRGB on a canvas", script.contains("getImageData"))
        for (attribute in listOf("data-theme", "data-theme-mode", "style", "class")) assertTrue("the relay does not watch $attribute", script.contains("'$attribute'"))
        assertTrue("an imported custom theme is a style tag rewritten in place, and the relay does not watch one", script.contains("'STYLE'") && script.contains("characterData: true"))
        assertTrue("the report rides the page's transport", script.contains("messageHandlers." + StripColour.MESSAGE_NAME))
    }
}
