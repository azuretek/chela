package com.azuretek.claw.android

import android.content.res.AssetManager
import org.json.JSONObject

/**
 * The token stylesheet the notice pages are styled by, ported from stylesheet() and
 * rootCss() in core/tokens.js, every value read from core/spec/tokens.json.
 *
 * banner.css names tokens and no colours, so the desktop inserts this sheet into its
 * banner and sweep views (applyTokenCss in desktop/src/main.js). Those pages cannot build
 * it themselves here: their CSP refuses the fetch a JSON module import makes. So the
 * host builds it, as the desktop's does, and [installation] hands it to a page as a
 * constructed sheet, which the CSP allows where an inline style element is refused.
 *
 * TokenCssParityTest holds the declarations to the spec, in both modes.
 */
class TokenCss(private val spec: JSONObject) {
    companion object {
        const val SPEC = "spec/tokens.json"

        fun bundled(assets: AssetManager): TokenCss = TokenCss(JSONObject(BundledSpec.text(assets, SPEC)))

        private fun dashed(name: String): String = name.replace(Regex("[A-Z]")) { "-" + it.value.lowercase() }

        private fun JSONObject.entries(): List<Pair<String, Any>> = keys().asSequence().map { it to get(it) }.toList()
    }

    private fun cardValue(value: Any): String {
        val text = value.toString()
        return if (value is String && text.startsWith("--")) "var($text)" else text
    }

    /** The custom properties for one mode, in the order rootCss() writes them. */
    fun declarations(mode: String): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        for ((name, value) in spec.getJSONObject("css").getJSONObject(mode).entries()) out.add(name to value.toString())
        for ((name, value) in spec.getJSONObject("shape").entries()) out.add(name to value.toString())
        val type = spec.getJSONObject("type")
        for ((step, size) in type.getJSONObject("size").entries()) out.add("--control-ui-text-$step" to size.toString())
        out.add("--font-body" to type.getJSONObject("font").getString("body"))
        for ((name, weight) in type.getJSONObject("weight").entries()) out.add("--notice-weight-$name" to weight.toString())
        for ((name, leading) in type.getJSONObject("leading").entries()) out.add("--notice-leading-$name" to leading.toString())
        val card = spec.getJSONObject("card")
        for ((name, value) in card.entries()) {
            if (value is JSONObject) continue
            out.add("--notice-" + dashed(name) to cardValue(value))
        }
        for ((name, value) in card.getJSONObject("dismiss").entries()) out.add("--notice-dismiss-" + dashed(name) to cardValue(value))
        for ((name, value) in card.getJSONObject("action").entries()) out.add("--notice-action-" + dashed(name) to cardValue(value))
        val tone = spec.getJSONObject("tone")
        for (t in listOf("error", "warn", "info", "ok")) {
            val entry = tone.getJSONObject(t)
            out.add("--notice-tone-$t-edge" to cardValue(entry.get("edge")))
            out.add("--notice-tone-$t-tint" to cardValue(entry.get("tint")))
        }
        return out
    }

    private fun root(mode: String): String =
        ":root {\n" + declarations(mode).joinToString("\n") { "  " + it.first + ": " + it.second + " !important;" } + "\n}\n"

    /** Dark by default and light under the light colour scheme, as stylesheet() writes it. */
    fun stylesheet(): String = "/* dark */\n" + root("dark") + "\n@media (prefers-color-scheme: light) {\n/* light */\n" + root("light") + "}\n"

    /** The document-start script that adopts the sheet on a page. */
    fun installation(): String = """
        (function () {
          if (window.__chelaTokenCss) { return; }
          window.__chelaTokenCss = true;
          try {
            var sheet = new CSSStyleSheet();
            sheet.replaceSync(${JsonText.quote(stylesheet())});
            document.adoptedStyleSheets = document.adoptedStyleSheets.concat([sheet]);
          } catch (e) {}
        })();
    """.trimIndent()
}
