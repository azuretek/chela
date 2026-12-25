package com.azuretek.claw.android

import android.content.res.AssetManager
import org.json.JSONObject

/**
 * The "App settings" control injected into the Control UI's sidebar footer, and the
 * bridge it calls to open this app's Settings.
 *
 * The script is core/spec/app-settings-affordance.json's one copy, read through
 * [BundledSpec] and installed as the file holds it. What differs between clients is
 * the bridge: the desktop points window.<global>.open at its IPC and the iPhone at a
 * WKScriptMessageHandler; this client's bridge posts to [MESSAGE_NAME] on the handler
 * [GatewayTransport] defines over its door, the same bytes the iPhone's bridge carries.
 * The injected control is the ONE way into Settings from the gateway page, as on the
 * iPhone, so there is no second settings button in this app.
 *
 * The other half is the way OUT to the Control UI's own settings: [controlUiSettingsSource]
 * presses the Control UI's own control through the config the script leaves, and
 * [controlUiSettingsReadySource] asks whether that destination has painted, so the
 * Settings surface is taken away only once there is something to reveal.
 *
 * AppSettingsAffordanceParityTest holds this to the spec the desktop and the iPhone
 * read; HostedPageTest proves the bridge opens Settings on a device.
 */
class AppSettingsAffordance(spec: JSONObject, private val product: String) {
    companion object {
        const val SPEC = "spec/app-settings-affordance.json"

        /** The handler name the bridge posts to, the iPhone's AppSettingsBridge.messageName. */
        const val MESSAGE_NAME = "clawAppSettings"

        fun bundled(assets: AssetManager, product: String): AppSettingsAffordance =
            AppSettingsAffordance(JSONObject(BundledSpec.text(assets, SPEC)), product)
    }

    val global: String = spec.getString("global")
    val configGlobal: String = spec.getString("configGlobal")
    val marker: String = spec.getString("marker")
    private val anchors: Map<String, String> = spec.getJSONObject("anchors").let { a -> a.keys().asSequence().associateWith { a.getString(it) } }
    private val routes: Map<String, String> = spec.optJSONObject("routes")?.let { r -> r.keys().asSequence().associateWith { r.getString(it) } } ?: emptyMap()
    private val handoff: JSONObject = spec.getJSONObject("handoff")
    val readyTimeoutMs: Long = handoff.getLong("readyTimeoutMs")
    val pollMs: Long = handoff.getLong("pollMs")
    val placementRetryMs: Long? = if (handoff.has("placementRetryMs")) handoff.getLong("placementRetryMs") else null

    /** The script, exactly as the spec holds it. */
    val script: String = spec.getJSONArray("script").let { s -> (0 until s.length()).joinToString("\n") { s.getString(it) } }

    /** What the script is handed, keys sorted: the words, the anchors and routes, and no resolved tokens yet. */
    private val configJson: String
        get() {
            val entries = mutableListOf(
                "anchors" to JsonText.obj(anchors.keys.sorted().map { it to JsonText.quote(anchors.getValue(it)) }),
                "label" to JsonText.quote("App settings"),
            )
            if (placementRetryMs != null) entries.add("placementRetryMs" to placementRetryMs.toString())
            entries.add("routes" to JsonText.obj(routes.keys.sorted().map { it to JsonText.quote(routes.getValue(it)) }))
            entries.add("tokens" to "{}")
            entries.add("tooltip" to JsonText.quote("$product settings"))
            return JsonText.obj(entries)
        }

    /** The document-start installation: the bridge, then the config, then the shared script. */
    fun installation(): String = listOf(
        "window.$global = {",
        "  open: function () {",
        "    try { window.webkit.messageHandlers.$MESSAGE_NAME.postMessage({}); } catch (e) {}",
        "  }",
        "};",
        "window.$configGlobal = $configJson;",
        script,
    ).joinToString("\n")

    /** Press the Control UI's own settings control; answers true when there was one to press. */
    fun controlUiSettingsSource(): String = """
        (function () {
          try {
            var config = window.$configGlobal;
            if (config && typeof config.openControlUiSettings === 'function') return config.openControlUiSettings();
          } catch (e) { return false; }
          return false;
        })()
    """.trimIndent()

    /** Whether the Control UI's settings page has arrived and painted; null when the spec names nothing to wait for. */
    fun controlUiSettingsReadySource(): String? {
        val surface = anchors["controlUiSettingsSurface"]?.takeIf { it.isNotEmpty() } ?: return null
        val route = routes["appearance"]?.takeIf { it.isNotEmpty() } ?: return null
        return """
            (function () {
              try {
                if (location.pathname !== ${JsonText.quote(route)}) return false;
                var node = document.querySelector(${JsonText.quote(surface)});
                if (!node) return false;
                var box = node.getBoundingClientRect();
                return box.width > 0 && box.height > 0;
              } catch (e) { return false; }
            })()
        """.trimIndent()
    }
}
