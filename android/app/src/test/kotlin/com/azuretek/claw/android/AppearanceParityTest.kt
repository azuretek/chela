package com.azuretek.claw.android

import android.content.res.Configuration
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parity with pageColorScheme() in core/appearance.js, against the same golden pairs
 * core/test/fixtures.test.js and the iPhone's AppearanceParityTests assert
 * (core/fixtures/appearance.json). The adapter half, the night bits a surface's context
 * is given, is pinned separately, as the iPhone pins its trait mapping.
 */
class AppearanceParityTest {
    @Test
    fun pageColorSchemeReproducesEveryFixture() {
        val cases = JSONObject(File("../../core", "fixtures/appearance.json").readText()).getJSONArray("cases")
        assertTrue("the fixture has no cases, so this test would prove nothing", cases.length() > 0)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val input = c.getJSONObject("input")
            val mode = if (input.isNull("mode")) null else input.getString("mode")
            assertEquals(c.getString("name"), c.getString("output"), Appearance.pageColorScheme(mode))
        }
    }

    @Test
    fun theNightModeAdapterMapsSchemeToConfiguration() {
        val night = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_YES
        val day = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_NO
        assertEquals(day, Appearance.nightMode("light", night))
        assertEquals(night, Appearance.nightMode("dark", day))
        // No resolved mode leaves the device's own answer alone, which is what keeps the
        // Control UI's System appearance reading the real system rather than a pin.
        assertEquals(night, Appearance.nightMode("system", night))
        assertEquals(day, Appearance.nightMode("system", day))
    }

    @Test
    fun thePagesAnswerIsReadAsAScheme() {
        assertEquals("dark", Appearance.schemeFromRead("\"dark\""))
        assertEquals("light", Appearance.schemeFromRead("\"light\""))
        assertEquals("system", Appearance.schemeFromRead("\"\""))
        assertEquals("system", Appearance.schemeFromRead("null"))
        assertEquals("system", Appearance.schemeFromRead(null))
        assertTrue(Appearance.pageModeRead.contains("data-theme-mode"))
    }
}
