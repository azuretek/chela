package com.azuretek.claw.android

import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import org.json.JSONTokener

/**
 * The appearance this client's own pages are drawn in, and where the answer comes from:
 * pageColorScheme() in core/appearance.js, the one decision every client answers from.
 *
 * The Control UI resolves its own light or dark and publishes it on its root
 * (data-theme-mode, then color-scheme). Our pages (Settings, About) are given that
 * answer, so they are drawn in the mode the page beside them is in, and a page that
 * resolved neither leaves the device to answer, so a live system change still reaches
 * them. The decision is ported, as ThemeTokens.pageColorScheme ports it on the iPhone,
 * and AppearanceParityTest holds it to core/fixtures/appearance.json.
 *
 * The adapter is this client's own, as overrideUserInterfaceStyle is the iPhone's and
 * nativeTheme.themeSource the desktop's: a web view's prefers-color-scheme follows its
 * context's theme, so a pinned scheme is a context whose configuration says night or day
 * ([nightMode], [context]), and "system" is the activity's own, which follows the device.
 */
object Appearance {
    const val LIGHT = "light"
    const val DARK = "dark"
    const val SYSTEM = "system"

    /** The scheme for a page that resolved [mode]: light and dark pin it, anything else is the device's. */
    fun pageColorScheme(mode: String?): String = when (mode) {
        LIGHT -> LIGHT
        DARK -> DARK
        else -> SYSTEM
    }

    /**
     * The read evaluated on the gateway page: the mode the Control UI resolved for its
     * palette, from the attribute it sets before its stylesheets load, falling back to
     * its colour scheme. An answer that is not one word (a page with nothing pinned
     * answers "light dark") is no answer, so the device decides rather than a guess.
     */
    val pageModeRead: String = """
        (function () {
          try {
            var root = document.documentElement;
            if (!root) { return ''; }
            var mode = root.getAttribute('data-theme-mode') || (root.style && root.style.colorScheme) || getComputedStyle(root).colorScheme || '';
            mode = String(mode).trim().toLowerCase();
            return mode === 'light' || mode === 'dark' ? mode : '';
          } catch (e) { return ''; }
        })()
    """.trimIndent()

    /** The scheme out of what evaluateJavascript answered for [pageModeRead]. */
    fun schemeFromRead(answer: String?): String {
        val mode = try {
            JSONTokener(answer ?: return SYSTEM).nextValue() as? String
        } catch (e: Exception) {
            null
        }
        return pageColorScheme(mode)
    }

    /** The night bits of a configuration for [scheme], given the device's own [deviceUiMode]. */
    fun nightMode(scheme: String, deviceUiMode: Int): Int {
        val night = when (scheme) {
            DARK -> Configuration.UI_MODE_NIGHT_YES
            LIGHT -> Configuration.UI_MODE_NIGHT_NO
            else -> return deviceUiMode
        }
        return (deviceUiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
    }

    /** The context a surface's web view is made in for [scheme]: the activity itself for the device's answer. */
    fun context(base: Context, scheme: String): Context {
        if (pageColorScheme(scheme) == SYSTEM) return base
        val config = Configuration(base.resources.configuration)
        config.uiMode = nightMode(scheme, config.uiMode)
        return ContextThemeWrapper(base, R.style.Theme_Nucleo).apply { applyOverrideConfiguration(config) }
    }
}
