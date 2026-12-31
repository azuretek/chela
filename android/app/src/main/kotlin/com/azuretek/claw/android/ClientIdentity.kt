package com.azuretek.claw.android

import android.content.res.AssetManager
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * The client's identity, published to every page this app hosts so the Control UI
 * can name the client it is running in.
 *
 * The script is the one in core/spec/client-identity.json, bundled and read at
 * runtime, so the desktop, iOS and this client install the same bytes. The rule
 * that reads the version and commit out of the build version IS ported, because it
 * runs here with this client's values, and ClientIdentityParityTest proves it
 * against the golden pairs the other two clients assert.
 */
object ClientIdentity {
    data class Parts(val version: String, val commit: String?, val dirty: Boolean)

    private val VERSION = Regex("^(\\d+)\\.(\\d+)\\.(\\d+)(?:-([0-9A-Za-z.-]+))?$")
    private val COMMIT = Regex("^[0-9a-fA-F]{7,40}$")
    private val COUNT = Regex("^\\d+$")

    /** The same rule as splitBuildVersion in core/client-identity.js. */
    fun split(buildVersion: String): Parts {
        val raw = buildVersion.trim()
        val match = VERSION.matchEntire(raw) ?: return Parts(raw, null, false)
        val prerelease = match.groupValues[4]
        if (prerelease.isEmpty()) return Parts(raw, null, false)
        val ids = prerelease.split(".").toMutableList()
        var dirty = false
        if (ids.size > 1 && ids.last() == "dirty") {
            dirty = true
            ids.removeAt(ids.size - 1)
        }
        var commit: String? = null
        if (ids.size >= 3 && COUNT.matches(ids[ids.size - 2]) && COMMIT.matches(ids[ids.size - 1])) {
            commit = ids.removeAt(ids.size - 1).lowercase()
        }
        val core = match.groupValues[1] + "." + match.groupValues[2] + "." + match.groupValues[3]
        return Parts(if (ids.isEmpty()) core else core + "-" + ids.joinToString("."), commit, dirty)
    }

    /** The published object, its keys in the spec's order. */
    fun identityJson(product: String, client: String, buildVersion: String, fields: List<String>): String {
        val parts = split(buildVersion)
        val values = mapOf<String, Any?>(
            "client" to client,
            "commit" to parts.commit,
            "dirty" to parts.dirty,
            "product" to product,
            "version" to parts.version,
        )
        return fields.joinToString(",", "{", "}") { field -> quote(field) + ":" + encode(values[field]) }
    }

    /**
     * The app as a push registration names it, `client` in what the page hands the
     * gateway: its id, product name and version, the commit and the dirty marker left
     * out. The same rule as registrationClient in core/client-identity.js;
     * core/fixtures/push-registration.json pins it.
     */
    fun registrationClient(product: String, client: String, buildVersion: String): JSONObject =
        JSONObject().put("id", client).put("product", product).put("version", split(buildVersion).version)

    /** The shared script plus the call that hands it this client's identity, or empty when the spec is missing. */
    fun installation(assets: AssetManager, product: String, client: String, buildVersion: String): String = try {
        val spec = JSONObject(BundledSpec.text(assets, "spec/client-identity.json"))
        val script = spec.getJSONArray("script").strings().joinToString("\n")
        val fields = spec.getJSONArray("fields").strings()
        if (script.isEmpty()) "" else script + "(" + identityJson(product, client, buildVersion, fields) + ");"
    } catch (e: Exception) {
        ""
    }

    /**
     * The expression evaluated on the gateway page to read its live identity, the same
     * bytes the desktop and the iPhone evaluate (core/spec/client-identity.json,
     * gatewayRead). It answers a JSON string, or the string null.
     */
    fun gatewayRead(spec: JSONObject): String = spec.optJSONArray("gatewayRead")?.strings()?.joinToString("\n").orEmpty()

    fun gatewayRead(assets: AssetManager): String = try {
        gatewayRead(JSONObject(BundledSpec.text(assets, "spec/client-identity.json")))
    } catch (e: Exception) {
        ""
    }

    private val GATEWAY_FIELDS = listOf("product", "version", "commit", "openclawVersion")

    /**
     * The gateway's identity out of the read's answer, or null: parseGatewayIdentity in
     * core/client-identity.js. Every field is a non-empty string or null, and an identity
     * that names neither version is no identity, so About draws no row rather than an
     * empty one.
     */
    fun parseGateway(answer: String?): JSONObject? {
        val raw = try {
            JSONTokener(answer ?: return null).nextValue() as? JSONObject
        } catch (e: Exception) {
            null
        } ?: return null
        val identity = JSONObject()
        for (key in GATEWAY_FIELDS) {
            val value = raw.opt(key)
            identity.put(key, if (value is String && value.isNotEmpty()) value else JSONObject.NULL)
        }
        return if (identity.isNull("version") && identity.isNull("openclawVersion")) null else identity
    }

    /**
     * The read's answer as evaluateJavascript hands it back: the expression's value, a
     * string, encoded as a JSON literal. Unwrapped once here so [parseGateway] reads what
     * the desktop's executeJavaScript and the iPhone's evaluateJavaScript read.
     */
    fun evaluated(result: String?): String? {
        if (result == null) return null
        return try {
            JSONTokener(result).nextValue() as? String
        } catch (e: Exception) {
            null
        }
    }

    private fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }

    private fun encode(value: Any?): String = when (value) {
        null -> "null"
        is Boolean -> value.toString()
        else -> quote(value.toString())
    }

    private fun quote(text: String): String {
        val out = StringBuilder("\"")
        for (ch in text) {
            when {
                ch == '"' -> out.append("\\\"")
                ch == '\\' -> out.append("\\\\")
                ch < ' ' -> out.append(String.format("\\u%04x", ch.code))
                else -> out.append(ch)
            }
        }
        return out.append('"').toString()
    }
}
