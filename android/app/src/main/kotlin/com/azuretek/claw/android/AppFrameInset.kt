package com.azuretek.claw.android

import android.content.res.AssetManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * The frame this client's chrome takes off the gateway page, published on the page's
 * root as the custom properties core/spec/app-frame-inset.json names, with the injected
 * rule that clamps the page's viewport-anchored overlays inside it.
 *
 * The spec's script builds the clamp; a client only hands over its numbers, in CSS
 * pixels, at document start ([installation]) and again whenever its chrome moves
 * ([setStatement]). This client lays the page out inside the system bars and the
 * keyboard (MainActivity applies those insets to the root), so, like the desktop whose
 * page sits below its strip, the band it publishes is the chrome drawn OVER the page:
 * none at first, and the band a native surface takes when one does.
 *
 * AppFrameInsetParityTest holds the installation to the spec the desktop and the iPhone
 * read; HostedPageTest proves the published values on a device.
 */
class AppFrameInset(spec: JSONObject) {
    companion object {
        const val SPEC = "spec/app-frame-inset.json"

        fun bundled(assets: AssetManager): AppFrameInset = AppFrameInset(JSONObject(BundledSpec.text(assets, SPEC)))

        private fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }
    }

    val global: String = spec.getString("global")
    val configGlobal: String = spec.getString("configGlobal")
    val initialGlobal: String = spec.getString("initialGlobal")
    val marker: String = spec.getString("marker")
    val properties: Map<String, String> = spec.getJSONObject("properties").let { p -> p.keys().asSequence().associateWith { p.getString(it) } }
    val clampSelectors: List<String> = spec.getJSONArray("clampSelectors").strings()
    val boundSelectors: List<String> = spec.getJSONArray("boundSelectors").strings()
    val boundCapEdges: List<String> = spec.getJSONArray("boundCapEdges").strings()

    /** The script, exactly as the spec holds it. */
    val script: String = spec.getJSONArray("script").strings().joinToString("\n")

    /** The spec's own fields, handed to the script before it runs, keys sorted as the iPhone writes them. */
    val configStatement: String
        get() = "window." + configGlobal + " = " + JsonText.obj(
            listOf(
                "boundCapEdges" to JsonText.strings(boundCapEdges),
                "boundSelectors" to JsonText.strings(boundSelectors),
                "marker" to JsonText.quote(marker),
                "properties" to JsonText.obj(properties.keys.sorted().map { it to JsonText.quote(properties.getValue(it)) }),
                "selectors" to JsonText.strings(clampSelectors),
            ),
        ) + ";"

    /** All four edges, rounded and never negative; an edge this client takes nothing from is published as zero. */
    fun insetJson(top: Double, bottom: Double): String = JsonText.obj(
        listOf(
            "bottom" to number(bottom),
            "left" to "0",
            "right" to "0",
            "top" to number(top),
        ),
    )

    private fun number(value: Double): String = maxOf(0.0, Math.rint(value)).toLong().toString()

    /** The document-start installation: the config, then this client's numbers, then the shared script. */
    fun installation(top: Double, bottom: Double): String =
        listOf(configStatement, "window." + initialGlobal + " = " + insetJson(top, bottom) + ";", script).joinToString("\n")

    /** Move the published frame on a live page, through the setter the script left. */
    fun setStatement(top: Double, bottom: Double): String = """
        (function () {
          try {
            var frame = window.$global;
            if (!frame || typeof frame.set !== 'function') return null;
            return frame.set(${insetJson(top, bottom)});
          } catch (e) { return null; }
        })()
    """.trimIndent()
}
