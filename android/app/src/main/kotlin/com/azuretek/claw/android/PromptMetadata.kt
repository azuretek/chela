package com.azuretek.claw.android

import android.content.Context
import android.content.res.AssetManager
import android.os.Build
import android.provider.Settings
import java.util.Locale
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject

/**
 * The client-context block, ported from core/prompt-metadata.js, plus the script this
 * client installs on the gateway page to put it on every outbound prompt.
 *
 * Every client sends the same block: a header carrying OpenClaw's own marker, then the
 * local facts an agent needs to answer "which client am I talking to". The gateway
 * strips a block whose header line ends with that marker, so it disappears from what a
 * person reads while the model still receives it on the turn it was sent.
 *
 * The rules that render the block ARE ported, because they run here with this client's
 * values, and PromptMetadataParityTest proves them against core/fixtures/prompt-metadata.json,
 * the golden pairs the desktop and the iPhone assert. The script is not ported at all:
 * it is read from the bundled core/spec/prompt-metadata.json, so the desktop, the iPhone
 * and this client install one copy of one script.
 *
 * Off until the reader turns it on in Settings, on the Behaviour tab, which is the
 * desktop's and the iPhone's default too: the facts include a device name, so the honest
 * default is opt-in.
 */
class PromptMetadata(spec: JSONObject) {
    companion object {
        const val SPEC = "spec/prompt-metadata.json"

        /** The header this client writes: it is a phone, so the mobile label, as on the iPhone. */
        const val CLIENT = "mobile"

        fun bundled(assets: AssetManager): PromptMetadata = PromptMetadata(JSONObject(BundledSpec.text(assets, SPEC)))

        private fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }

        /** JavaScript's \s, which is wider than the JVM's: the same set trim() removes. */
        private const val JS_SPACE = "\\t\\n\\u000B\\f\\r \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF"
        private val CONTROL = Regex("[\\u0000-\\u001f\\u007f]")
        private val RUNS = Regex("[$JS_SPACE]+")
        private val EDGES = Regex("^[$JS_SPACE]+|[$JS_SPACE]+$")
    }

    val marker: String = spec.getString("marker")
    private val headers: Map<String, String> = spec.getJSONObject("headers").let { h -> h.keys().asSequence().associateWith { h.getString(it) } }
    val framing: List<String> = spec.optJSONArray("framing")?.strings().orEmpty()
    val closing: List<String> = spec.optJSONArray("closing")?.strings().orEmpty()
    val fields: List<String> = spec.getJSONArray("fields").strings()
    private val maxValueLength: Int = spec.getInt("maxValueLength")
    private val fallback: String = spec.getString("fallback")
    val global: String = spec.getString("global")

    /** The hook, exactly as the spec holds it. One copy, every engine. */
    val script: String = spec.getJSONArray("hook").strings().joinToString("\n")

    /** The header line for a client, which must END with the marker for the gateway to strip the block. */
    fun header(client: String = CLIENT): String = (headers[client] ?: headers["desktop"].orEmpty()) + ": " + marker

    /** How a client names itself to the agent: the label, then the version when there is one. */
    fun clientIdentity(label: String, version: String): String = if (version.isEmpty()) label else "$label $version"

    /** Keep machine-controlled values on one bounded line inside the block, in core's order. */
    fun clean(value: String?): String {
        var text = CONTROL.replace(value ?: "", " ")
        // Angle brackets and the marker itself would let a value forge a header line or close the block early.
        text = text.replace("<", "\u2039").replace(">", "\u203A")
        if (marker.isNotEmpty()) text = text.split(marker).joinToString(" ")
        text = EDGES.replace(RUNS.replace(text, " "), "")
        // Counted in UTF-16 units, as String.prototype.slice counts, so a long value is cut where core cuts it.
        val bounded = text.take(maxValueLength)
        return bounded.ifEmpty { fallback }
    }

    /** Render the block from whatever facts this client gathered; a field it does not have is left out. */
    fun formatBlock(metadata: Map<String, String?>, client: String = CLIENT): String {
        val lines = mutableListOf(header(client))
        lines += framing
        for (field in fields) {
            val value = metadata[field] ?: continue
            lines += field + ": " + clean(value)
        }
        lines += closing
        return lines.joinToString("\n")
    }

    /**
     * This device's facts, from values the caller read off the platform ([collect]).
     *
     * Deliberately absent, as on the iPhone: `user` and `home`. A phone has no OS account
     * and no home directory that means anything to anyone, and sending an app sandbox path
     * would report something nobody asked for.
     */
    fun facts(host: String?, release: String, model: String, locale: String, timezone: String, label: String, version: String): Map<String, String> =
        linkedMapOf(
            "host" to clean(host),
            "os" to clean("Android $release on $model"),
            "locale" to clean(locale),
            "timezone" to clean(timezone),
            "client" to clean(clientIdentity(label, version)),
        )

    /** The facts this device reports for itself: the name the reader gave it, the OS and model, the locale and zone. */
    fun collect(context: Context, label: String, version: String): Map<String, String> {
        val named = try { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) } catch (e: Exception) { null }
        val model = listOf(Build.MANUFACTURER, Build.MODEL).filter { !it.isNullOrBlank() }.distinct().joinToString(" ")
        return facts(
            host = named?.takeIf { it.isNotBlank() } ?: Build.MODEL,
            release = Build.VERSION.RELEASE ?: "",
            model = if (Build.DEVICE.isNullOrBlank()) model else "$model (${Build.DEVICE})",
            locale = Locale.getDefault().toLanguageTag(),
            timezone = TimeZone.getDefault().id,
            label = label,
            version = version,
        )
    }

    /**
     * The configuration the hook reads, as the statement that sets it, keys sorted as the
     * iPhone writes them. A separate statement rather than text spliced into the script, so
     * the script body has no per-platform parts and every engine runs identical bytes.
     */
    fun configuration(enabled: Boolean, block: String, client: String = CLIENT): String =
        "window." + global + " = " + JsonText.obj(
            listOf(
                "block" to JsonText.quote(block),
                "enabled" to enabled.toString(),
                "header" to JsonText.quote(header(client)),
                "marker" to JsonText.quote(marker),
            ),
        ) + ";"

    /** What the gateway page is handed at document start: the configuration, then the shared hook. */
    fun installation(enabled: Boolean, block: String): String = configuration(enabled, block) + "\n" + script
}
