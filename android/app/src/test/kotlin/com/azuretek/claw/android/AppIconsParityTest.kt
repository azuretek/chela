package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Android half of the themed icon: an accent picks the same bucket the desktop's
 * core/app-icons.js picks, checked against the samples that module wrote into
 * core/spec/app-icons.json (the iPhone's AppIconsTests reads the same file), and every
 * bucket and mode is a launcher alias the manifest declares, with its own art.
 */
class AppIconsParityTest {
    private val spec = JSONObject(File("../../core", "spec/app-icons.json").readText())
    private val icons = AppIcons(spec)
    private val res = File("src/main/res")
    private val manifest = File("src/main/AndroidManifest.xml").readText()

    @Test
    fun everySampleChoosesTheBucketTheDesktopChose() {
        val samples = spec.getJSONArray("samples")
        assertTrue("the spec carries no samples", samples.length() > 0)
        for (i in 0 until samples.length()) {
            val sample = samples.getJSONObject(i)
            assertEquals(sample.getString("accent"), sample.getString("bucket"), icons.bucket(sample.getString("accent"))?.id)
        }
        assertEquals("no accent is the primary icon", icons.primary, icons.bucket(null))
        assertEquals(1, icons.buckets.count { it.primary })
    }

    @Test
    fun hexReadsEveryFormTheAccentArrivesIn() {
        assertEquals("#5ab6d8", AppIcons.hex("rgb(90, 182, 216)"))
        assertEquals("#5ab6d8", AppIcons.hex("rgba(90, 182, 216, 0.5)"))
        assertEquals("#5ab6d8", AppIcons.hex("rgb(90 182 216)"))
        assertEquals("#5ab6d8", AppIcons.hex("#5AB6D8"))
        assertEquals("#ffffff", AppIcons.hex("#fff"))
        assertNull(AppIcons.hex("oklch(0.7 0.1 350)"))
        assertNull(AppIcons.hex("rgb(300, 0, 0)"))
        assertNull(AppIcons.hex(null))
    }

    @Test
    fun aStoredChoiceResolvesToItsBucketOrTheAccentAndAnythingUnknownReadsAsAuto() {
        assertEquals("theme", icons.auto)
        assertEquals(icons.auto, icons.normalizeChoice(null))
        assertEquals(icons.auto, icons.normalizeChoice("h999"))
        assertEquals("h142", icons.normalizeChoice("h142"))
        val blue = sample("h232")
        assertEquals("h232", icons.bucketForChoice(icons.auto, blue)?.id)
        assertEquals("a chosen bucket is drawn whatever the accent", "h142", icons.bucketForChoice("h142", blue)?.id)
        assertEquals("a stale choice follows the accent", "h232", icons.bucketForChoice("gone", blue)?.id)
        // The colour that stands for a bucket, which the picker draws each cell from, maps
        // back to that bucket, so the spec's colours and this port agree.
        for (b in icons.buckets) assertEquals(b.id, icons.bucket(b.accent)?.id)
    }

    @Test
    fun everyBucketAndModeIsALauncherAliasInTheManifest() {
        val aliases = Regex("<activity-alias\\b([\\s\\S]*?)</activity-alias>").findAll(manifest).map { it.groupValues[1] }.toList()
        fun attr(body: String, name: String) = Regex("android:$name=\"([^\"]*)\"").find(body)?.groupValues?.get(1)
        val declared = aliases.map { attr(it, "name")?.removePrefix(".") }
        assertEquals("the manifest's aliases and the spec's buckets and modes", icons.iconNames.sorted(), declared.filterNotNull().sorted())
        for (body in aliases) {
            val name = attr(body, "name")!!.removePrefix(".")
            assertEquals("$name draws its own icon", "@mipmap/$name", attr(body, "icon"))
            assertEquals("$name opens the app", ".MainActivity", attr(body, "targetActivity"))
            assertTrue("$name is not a launcher entry", body.contains("android.intent.category.LAUNCHER"))
            assertEquals("only the default icon is enabled at install", (name == icons.defaultIcon).toString(), attr(body, "enabled"))
            assertTrue("$name has no adaptive icon", File(res, "mipmap-anydpi-v26/$name.xml").isFile)
            assertTrue("$name has no art", File(res, "drawable-nodpi/$name.png").isFile)
        }
        val activity = Regex("<activity\\b[\\s\\S]*?(/>|</activity>)").find(manifest)!!.value
        assertFalse("MainActivity is a launcher entry of its own, so two icons would show", activity.contains("LAUNCHER"))
        assertTrue("the app's own icon is not the default one", manifest.contains("android:icon=\"@mipmap/" + icons.defaultIcon + "\""))
    }

    @Test
    fun everyLauncherIconCarriesItsOwnArt() {
        // An alias that exists but draws another one's art switches to an icon that looks
        // unchanged, the fault the iPhone's AppIconsTests names too.
        val seen = HashMap<String, String>()
        for (name in icons.iconNames) {
            val bytes = File(res, "drawable-nodpi/$name.png").readBytes()
            val key = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            assertNull("$name has the same art as " + seen[key], seen[key])
            seen[key] = name
        }
    }

    @Test
    fun theModeIsTheInterfacesAndTheDeviceOnlyWhenItResolvedNone() {
        assertEquals("light", AppIcons.mode("light", true))
        assertEquals("dark", AppIcons.mode("dark", false))
        assertEquals("dark", AppIcons.mode(null, true))
        assertEquals("light", AppIcons.mode(null, false))
    }

    @Test
    fun aThemeChangeSwitchesTheIcon() {
        val launcher = FakeLauncher(icons.defaultIcon)
        val follower = AppIconFollower(icons, launcher) { icons.auto }
        assertEquals("app_icon_h232_dark", follower.follow(tokens(sample("h232"), "dark"), true))
        assertEquals("app_icon_h142_dark", follower.follow(tokens(sample("h142"), "dark"), true))
        assertEquals(listOf("app_icon_h232_dark", "app_icon_h142_dark"), launcher.shown)
    }

    @Test
    fun aLightDarkChangeSwitchesTheIcon() {
        val launcher = FakeLauncher(icons.defaultIcon)
        val follower = AppIconFollower(icons, launcher) { icons.auto }
        follower.follow(tokens(sample("h52"), "light"), false)
        follower.follow(tokens(sample("h52"), "dark"), false)
        assertEquals(listOf("app_icon_h52_light", "app_icon_h52_dark"), launcher.shown)
    }

    @Test
    fun nothingIsAskedWhenTheIconAlreadyMatchesOrTheresNothingToRead() {
        val launcher = FakeLauncher("app_icon_h52_dark")
        val follower = AppIconFollower(icons, launcher) { icons.auto }
        assertNull(follower.follow(tokens(sample("h52"), "dark"), true))
        assertNull("no page yet must not move the icon", follower.follow(emptyMap(), true))
        assertNull("an accent no reader can parse must not move it either", follower.follow(mapOf(AppIcons.ACCENT to "oklch(0.7 0.1 350)"), true))
        assertEquals(emptyList<String>(), launcher.shown)
    }

    @Test
    fun aBucketChosenInSettingsIsShownWhateverTheAccent() {
        var choice = "h292"
        val launcher = FakeLauncher(icons.defaultIcon)
        val follower = AppIconFollower(icons, launcher) { choice }
        assertEquals("app_icon_h292_light", follower.follow(tokens(sample("h142"), "light"), true))
        assertEquals("before any page has been read too", "app_icon_h292_dark", follower.follow(emptyMap(), true))
        choice = icons.auto
        assertEquals("back to following the theme", "app_icon_h142_light", follower.follow(tokens(sample("h142"), "light"), true))
    }

    @Test
    fun theProbesAnswerIsReadAsTheIPhoneKeysIt() {
        // evaluateJavascript hands a returned string back JSON-quoted.
        val answer = JSONObject.quote(JSONObject().put("--accent", "rgb(90, 182, 216)").put("--color-scheme", "light").toString())
        val read = AppIconHost.parse(answer)
        assertEquals("rgb(90, 182, 216)", read[AppIcons.ACCENT])
        assertEquals("light", read[AppIcons.SCHEME])
        assertEquals(emptyMap<String, String>(), AppIconHost.parse("null"))
        assertEquals(emptyMap<String, String>(), AppIconHost.parse(null))
        assertTrue("the probe does not read the accent", AppIconHost.PROBE.contains("getPropertyValue('--accent')"))
        assertTrue("the probe does not read the mode the Control UI resolved", AppIconHost.PROBE.contains("data-theme-mode"))
        assertNotNull(icons.defaultIcon)
    }

    private fun sample(bucket: String): String {
        val samples = spec.getJSONArray("samples")
        return (0 until samples.length()).map { samples.getJSONObject(it) }.first { it.getString("bucket") == bucket }.getString("accent")
    }

    private fun tokens(accent: String, scheme: String) = mapOf(AppIcons.ACCENT to accent, AppIcons.SCHEME to scheme)

    private class FakeLauncher(var current: String?) : LauncherIcons {
        val shown = mutableListOf<String>()
        override fun current(): String? = current
        override fun show(name: String) {
            shown.add(name)
            current = name
        }
    }
}
