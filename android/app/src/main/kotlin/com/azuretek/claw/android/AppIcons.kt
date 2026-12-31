package com.azuretek.claw.android

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.AssetManager
import android.content.res.Configuration
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.pow
import org.json.JSONArray
import org.json.JSONObject

/**
 * The app icon for the live Control UI theme, chosen from its accent alone.
 *
 * Mirrors core/app-icons.js through the bundled core/spec/app-icons.json, which is
 * generated from it, the way the iPhone's AppIcons.swift does. Nothing here knows a
 * theme: the app ships one launcher icon per BUCKET and mode (hues evenly spaced round
 * the wheel, plus a neutral pair), and an accent takes the nearest hue, or the neutral
 * pair when it has no real colour. The buckets, the neutral threshold, the auto choice
 * and the colour that stands for each bucket are all read from the spec; only the
 * decision is ported, and AppIconsParityTest holds it to the samples the desktop wrote.
 */
class AppIcons(spec: JSONObject) {
    companion object {
        const val SPEC = "spec/app-icons.json"

        /** The token the accent is published under, the name the iPhone's follower reads. */
        const val ACCENT = "--accent"

        /** The resolved appearance, carried beside the tokens under the iPhone's ThemeTokens.schemeKey. */
        const val SCHEME = "--color-scheme"

        val MODES = listOf("light", "dark")

        fun bundled(assets: AssetManager): AppIcons = AppIcons(JSONObject(BundledSpec.text(assets, SPEC)))

        /**
         * The mode the icon takes: the one the Control UI resolved, and the device's only
         * when the page resolved none. The iPhone's AppIcons.mode.
         */
        fun mode(scheme: String?, deviceIsDark: Boolean): String = when (scheme?.lowercase()) {
            "light" -> "light"
            "dark" -> "dark"
            else -> if (deviceIsDark) "dark" else "light"
        }

        private val HEX = Regex("^#([0-9a-f]{3}|[0-9a-f]{6})$")
        private val RGB = Regex("^rgba?\\(\\s*([\\d.]+)[\\s,]+([\\d.]+)[\\s,]+([\\d.]+)")

        /** `#rgb`, `#rrggbb`, or the `rgb()`/`rgba()` a computed style reports, as `#rrggbb`; null otherwise. core/app-icons.js hex(). */
        fun hex(value: String?): String? {
            val raw = value?.trim()?.lowercase() ?: return null
            HEX.find(raw)?.let { m ->
                val d = m.groupValues[1]
                return "#" + if (d.length == 3) d.map { "$it$it" }.joinToString("") else d
            }
            val m = RGB.find(raw) ?: return null
            val parts = m.groupValues.drop(1).map { it.toDoubleOrNull() ?: return null }
            if (parts.any { !it.isFinite() || it < 0 || it > 255 }) return null
            return "#" + parts.joinToString("") { "%02x".format(Math.round(it).toInt()) }
        }

        /** OKLCH chroma and hue (degrees) of a `#rrggbb` colour, as core/app-icons.js lch(). */
        fun chromaAndHue(hex: String): Pair<Double, Double>? {
            if (hex.length != 7 || hex[0] != '#') return null
            fun channel(i: Int): Double? = hex.substring(i, i + 2).toIntOrNull(16)?.let { it / 255.0 }
            fun linear(c: Double): Double = if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
            val r = linear(channel(1) ?: return null)
            val g = linear(channel(3) ?: return null)
            val b = linear(channel(5) ?: return null)
            val l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
            val m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
            val s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
            val a = 1.9779984951 * l - 2.428592205 * m + 0.4505937099 * s
            val bb = 0.0259040371 * l + 0.7827717662 * m - 0.808675766 * s
            val hue = ((atan2(bb, a) * 180 / Math.PI) + 360) % 360
            return hypot(a, bb) to hue
        }

        /** The shortest way round the wheel between two hues, core/app-icons.js distance(). */
        private fun distance(a: Double, b: Double): Double = abs((((a - b) % 360) + 540) % 360 - 180)
    }

    data class Bucket(val id: String, val name: String, val hue: Double?, val primary: Boolean, val accent: String) {
        /**
         * The launcher icon for this bucket in one mode: the activity alias, the drawable
         * and the adaptive icon all carry this name, as core/app-icons.js androidIconName
         * writes it. Every bucket has one per mode, the primary's included.
         */
        fun iconName(mode: String): String = "app_icon_" + id + "_" + (if (mode == "light") "light" else "dark")
    }

    val neutralChroma: Double = spec.getDouble("neutralChroma")

    /** The choice that follows the live accent, core/app-icons.js AUTO. */
    val auto: String = spec.getString("auto")

    val buckets: List<Bucket> = spec.getJSONArray("buckets").let { list ->
        (0 until list.length()).map { list.getJSONObject(it) }.map { b ->
            Bucket(b.getString("id"), b.getString("name"), if (b.isNull("hue")) null else b.getDouble("hue"), b.optBoolean("primary"), b.getString("accent"))
        }
    }

    val primary: Bucket? = buckets.firstOrNull { it.primary }

    /** Every launcher icon this app ships, one per bucket and mode. */
    val iconNames: List<String> = buckets.flatMap { b -> MODES.map { b.iconName(it) } }

    /** The icon a fresh install shows: the primary bucket's neon icon, the desktop's default. */
    val defaultIcon: String? = primary?.iconName("dark")

    /** The bucket for an accent: neutral when it has no real colour, else the nearest hue, and the primary when there is none to read. */
    fun bucket(accent: String?): Bucket? {
        val h = hex(accent) ?: return primary
        val (chroma, hue) = chromaAndHue(h) ?: return primary
        if (chroma < neutralChroma) return buckets.lastOrNull { it.hue == null }
        return buckets.filter { it.hue != null }.minByOrNull { distance(it.hue!!, hue) }
    }

    /** A stored choice as a bucket id or the auto value; anything else reads as auto. core/app-icons.js normalizeChoice(). */
    fun normalizeChoice(choice: String?): String = if (choice != null && buckets.any { it.id == choice }) choice else auto

    /** The bucket a choice picks: the named one, or the accent's own for auto. core/app-icons.js bucketForChoice(). */
    fun bucketForChoice(choice: String?, accent: String?): Bucket? {
        val id = normalizeChoice(choice)
        return if (id == auto) bucket(accent) else buckets.first { it.id == id }
    }
}

/** The part of PackageManager the follower uses, so the tests can hold it to a switch without a real one. */
interface LauncherIcons {
    /** The launcher icon showing now, or null when none of them is enabled. */
    fun current(): String?

    /** Show [name]: enable its alias first, so the launcher is never left with no entry, then disable every other. */
    fun show(name: String)
}

/**
 * The launcher icons as activity aliases, switched through PackageManager.
 *
 * DONT_KILL_APP on every change, and the change is made when the app leaves the screen
 * ([AppIconHost.leaving]) rather than while it is in use: a launcher alias is the
 * component the task was started under, and disabling the one showing can end that task.
 */
class PackageLauncherIcons(context: Context, private val icons: AppIcons) : LauncherIcons {
    private val pm = context.packageManager
    private val pkg = context.packageName

    private fun component(name: String) = ComponentName(pkg, "$pkg.$name")

    private fun enabled(name: String): Boolean = when (pm.getComponentEnabledSetting(component(name))) {
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
        // The manifest's own answer: the default icon is the one alias it enables.
        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> name == icons.defaultIcon
        else -> false
    }

    override fun current(): String? = icons.iconNames.firstOrNull { enabled(it) }

    override fun show(name: String) {
        pm.setComponentEnabledSetting(component(name), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        for (other in icons.iconNames) {
            if (other != name && enabled(other)) {
                pm.setComponentEnabledSetting(component(other), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
            }
        }
    }
}

/**
 * Keeps the launcher icon on the live theme: its accent's bucket, in the mode the Control
 * UI resolved (paper for light, neon for dark), or the bucket chosen in Settings. The
 * iPhone's AppIconFollower, over [LauncherIcons] for its AlternateIconSetting.
 */
class AppIconFollower(private val icons: AppIcons, private val launcher: LauncherIcons, private val choice: () -> String?) {
    /**
     * The icon the tokens call for, or null when there is nothing to read yet (no page, or
     * a page that published no accent) and no bucket was chosen by hand, which must not
     * move the icon.
     */
    fun target(tokens: Map<String, String>, deviceIsDark: Boolean): String? {
        val chosen = icons.normalizeChoice(choice())
        val accent = tokens[AppIcons.ACCENT]
        if (chosen == icons.auto && AppIcons.hex(accent) == null) return null
        val bucket = icons.bucketForChoice(chosen, accent) ?: return null
        return bucket.iconName(AppIcons.mode(tokens[AppIcons.SCHEME], deviceIsDark))
    }

    /** Shows the icon the tokens call for, when it is not the one showing. Returns the name it showed, or null. */
    fun follow(tokens: Map<String, String>, deviceIsDark: Boolean): String? {
        val name = target(tokens, deviceIsDark) ?: return null
        if (name == launcher.current()) return null
        launcher.show(name)
        return name
    }
}

/**
 * The icon's host in the app: the stored choice, the live tokens last read off the
 * gateway page, the picker's list for the shared Settings page, and the follower.
 *
 * The tokens are READ from the page rather than relayed, as on the iPhone: [PROBE] asks
 * the page for its computed accent and the mode it resolved, and is run when Settings
 * opens (so the picker previews in the mode in force) and when the app leaves the screen,
 * which is when the launcher entry is switched.
 */
class AppIconHost(
    private val context: Context,
    val icons: AppIcons,
    private val launcher: LauncherIcons = PackageLauncherIcons(context, icons),
) {
    companion object {
        const val PREFS = "chela.appIcon"
        private const val CHOICE_KEY = "choice"

        /**
         * Read the live accent and the resolved mode out of the Control UI page, as a JSON
         * object keyed the way the iPhone's ThemeTokens probe keys them.
         *
         * The accent is read from the computed style, so a palette authored in color-mix()
         * or oklch() arrives as the engine resolved it. A value that is not already hex or
         * rgb() is painted onto a one-pixel canvas and read back, which is the iPhone's
         * answer to Chromium keeping oklch() in the computed value: the decision reads
         * hex and rgb() only. The mode is the attribute the Control UI sets for itself
         * (data-theme-mode), then the computed color-scheme, and only a single answer.
         */
        val PROBE = """
            (function () {
              try {
                var root = document.documentElement;
                if (!root) { return '{}'; }
                var computed = getComputedStyle(root);
                var out = {};
                var accent = String(computed.getPropertyValue('${AppIcons.ACCENT}') || '').trim();
                if (accent && !/^(#[0-9a-f]{3,8}|rgba?\([^()]*\))${'$'}/i.test(accent)) {
                  var canvas = document.createElement('canvas');
                  canvas.width = 1;
                  canvas.height = 1;
                  var paint = canvas.getContext('2d');
                  var seen = '';
                  if (paint) {
                    paint.fillStyle = 'rgba(0, 0, 0, 0)';
                    paint.fillStyle = accent;
                    paint.fillRect(0, 0, 1, 1);
                    var px = paint.getImageData(0, 0, 1, 1).data;
                    if (px[3]) { seen = 'rgb(' + px[0] + ', ' + px[1] + ', ' + px[2] + ')'; }
                  }
                  accent = seen;
                }
                if (accent) { out['${AppIcons.ACCENT}'] = accent; }
                var mode = root.getAttribute('data-theme-mode') || (root.style && root.style.colorScheme) || computed.colorScheme || '';
                mode = String(mode).trim().toLowerCase();
                if (mode === 'light' || mode === 'dark') { out['${AppIcons.SCHEME}'] = mode; }
                return JSON.stringify(out);
              } catch (e) { return '{}'; }
            })()
        """.trimIndent()

        /** The probe's answer as a map; evaluateJavascript hands the returned string back JSON-quoted. */
        fun parse(result: String?): Map<String, String> {
            if (result.isNullOrEmpty() || result == "null") return emptyMap()
            return try {
                val inner = JSONArray("[$result]").get(0)
                val obj = if (inner is String) JSONObject(inner) else inner as? JSONObject ?: return emptyMap()
                obj.keys().asSequence().associateWith { obj.optString(it) }.filterValues { it.isNotEmpty() }
            } catch (e: Exception) {
                emptyMap()
            }
        }
    }

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The stored choice: the auto value or one bucket id, normalised so a stale value reads as auto. */
    var choice: String
        get() = icons.normalizeChoice(prefs.getString(CHOICE_KEY, null))
        set(value) {
            prefs.edit().putString(CHOICE_KEY, icons.normalizeChoice(value)).apply()
        }

    /** The tokens last read off a page that published an accent; a page that published none leaves them. */
    var tokens: Map<String, String> = emptyMap()
        private set

    val follower = AppIconFollower(icons, launcher) { choice }

    /** Take a probe's answer; true when it changed what the icon is chosen from. */
    fun read(result: String?): Boolean {
        val read = parse(result)
        if (AppIcons.hex(read[AppIcons.ACCENT]) == null || read == tokens) return false
        tokens = read
        return true
    }

    fun deviceIsDark(): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    /**
     * What the Settings picker is drawn from, the desktop's `iconChoices`: the auto value,
     * the mode to preview in first, and each bucket's id, name and the colour that stands
     * for it, all from the spec, so a bucket added upstream is offered with no change here.
     */
    fun choices(): JSONObject {
        val list = JSONArray()
        for (b in icons.buckets) list.put(JSONObject().put("id", b.id).put("name", b.name).put("accent", b.accent))
        return JSONObject()
            .put("auto", icons.auto)
            .put("mode", AppIcons.mode(tokens[AppIcons.SCHEME], deviceIsDark()))
            .put("buckets", list)
    }

    /** The app is leaving the screen: show the launcher icon the theme or the choice calls for. */
    fun leaving(): String? {
        val shown = try {
            follower.follow(tokens, deviceIsDark())
        } catch (e: Exception) {
            android.util.Log.w("NucleoIcon", "could not change the launcher icon: " + e.message)
            null
        }
        if (shown != null) android.util.Log.i("NucleoIcon", "launcher icon is now $shown")
        return shown
    }
}
