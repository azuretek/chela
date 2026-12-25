package com.azuretek.claw.android

import android.content.res.AssetManager
import java.net.URI
import org.json.JSONArray
import org.json.JSONObject

/**
 * Whether an address is an OpenClaw gateway, and the sentence that says so, ported from
 * core/gateway-identity.js.
 *
 * Answering is not identifying: a typo that lands on a router's admin page or a captive
 * portal answers too. So before this client points a web view at an address it asks
 * what the address served, and the rule that reads the answer has one owner,
 * core/spec/gateway-identity.json, which this client bundles and reads through
 * [BundledSpec]: the payload attributes that PROVE an OpenClaw Control UI, the health
 * marker and headers that only corroborate one, the read window, and every sentence.
 * Nothing of it is written here.
 *
 * GatewayIdentityParityTest holds the decision to core/fixtures/gateway-identity.json,
 * the cases core/test/gateway-identity.test.js and GatewayIdentityParityTests.swift
 * assert. What it is NOT: authentication. A host that serves real OpenClaw markup is
 * accepted whether it is your gateway or someone else's.
 */
class GatewayIdentity(spec: JSONObject) {
    companion object {
        const val SPEC = "spec/gateway-identity.json"

        fun bundled(assets: AssetManager): GatewayIdentity = GatewayIdentity(JSONObject(BundledSpec.text(assets, SPEC)))

        private fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }
    }

    /** How strong an acceptance was, so a caller can say which rule ran. */
    enum class Strength(val wire: String) {
        PAYLOAD("payload"),
        CORROBORATED("corroborated"),
    }

    /** One response, as far as the rule needs it. */
    data class Response(val status: Int?, val contentType: String?, val body: String?)

    /** What a probe saw: the document, the health marker, the document's headers, or the error that stopped it. */
    data class Observed(
        val document: Response? = null,
        val health: Response? = null,
        val headers: Map<String, String> = emptyMap(),
        val error: String? = null,
    )

    data class Verdict(val ok: Boolean, val strength: Strength?, val status: Int?, val message: String)

    val payloadAttributes: List<String> = spec.getJSONArray("payloadAttributes").strings()
    val healthPath: String = spec.getString("healthPath")
    private val healthOkKey: String = spec.getString("healthOkKey")
    val headerNames: List<String> = spec.getJSONArray("headerNames").strings()
    val maxBytes: Int = spec.getInt("maxBytes")
    private val messages: JSONObject = spec.getJSONObject("messages")

    /** True when [body] carries one of OpenClaw's own payload markers, inside the read window. */
    fun carriesPayloadMarker(body: String?): Boolean {
        if (body.isNullOrEmpty()) return false
        val window = if (body.length > maxBytes) body.substring(0, maxBytes) else body
        return payloadAttributes.any { window.contains(it) }
    }

    /** The document to ask for, and the health markers to try: the origin's, then one under the base path. */
    fun probeTargets(raw: String): Pair<String?, List<String>> {
        val uri = try { URI(raw.trim()) } catch (e: Exception) { return null to emptyList() }
        val scheme = uri.scheme?.lowercase()
        if ((scheme != "http" && scheme != "https") || uri.host.isNullOrEmpty()) return null to emptyList()
        val origin = scheme + "://" + uri.host + (if (uri.port >= 0) ":" + uri.port else "")
        val path = if (uri.rawPath.isNullOrEmpty()) "/" else uri.rawPath
        val health = mutableListOf(origin + healthPath)
        val dir = if (path.endsWith("/")) path else path.substring(0, path.lastIndexOf('/') + 1)
        if (dir.isNotEmpty() && dir != "/") {
            val underBase = origin + dir + healthPath.trimStart('/')
            if (underBase !in health) health.add(underBase)
        }
        val document = origin + path + (uri.rawQuery?.let { "?$it" } ?: "")
        return document to health
    }

    /** The decision, and the sentence that says which rule made it. */
    fun identify(observed: Observed): Verdict {
        val document = observed.document
        val status = document?.status
        val sawDocument = document != null && status != null
        val marker = carriesPayloadMarker(document?.body)
        val headerCount = headerNames.count { !observed.headers[it].isNullOrEmpty() }
        val healthOk = isHealthMarker(observed.health)

        if (marker) {
            return Verdict(true, Strength.PAYLOAD, status, fill("reached", "status" to (status?.toString() ?: "?")))
        }
        val isHtml = (document?.contentType ?: "").lowercase().contains("html")
        if (sawDocument && isHtml && status!! > 0 && status < 500 && headerCount == headerNames.size && healthOk) {
            return Verdict(true, Strength.CORROBORATED, status, fill("reachedCorroborated", "status" to status.toString()))
        }
        if (!sawDocument) {
            val message = observed.error?.let { fill("unreachableNoDocument", "reason" to it) } ?: messages.getString("notOpenClawNoDocument")
            return Verdict(false, null, null, message)
        }
        return Verdict(false, null, status, fill("notOpenClaw", "status" to status.toString()))
    }

    /** Whether the health response is the marker, a JSON body whose ok key is true, rather than merely an answer. */
    private fun isHealthMarker(health: Response?): Boolean {
        if (health == null || health.status != 200) return false
        if (!(health.contentType ?: "").lowercase().contains("json")) return false
        val body = health.body
        if (body.isNullOrEmpty()) return false
        return try {
            JSONObject(body).opt(healthOkKey) == true
        } catch (e: Exception) {
            false
        }
    }

    /** A sentence from the spec with its placeholders filled; an unknown one is left in place. */
    private fun fill(name: String, vararg values: Pair<String, String>): String {
        var out = messages.getString(name)
        for ((key, value) in values) out = out.replace("{" + key + "}", value)
        return out
    }
}
