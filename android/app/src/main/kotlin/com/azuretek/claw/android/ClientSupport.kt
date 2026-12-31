package com.azuretek.claw.android

import android.content.res.AssetManager
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/**
 * Whether this build is older than the gateway it is connected to supports, and the
 * update prompt that says so (core/spec/client-support.json).
 *
 * The spec is bundled for its page script, which the desktop and the iPhone install as
 * the same bytes; the script hears the Control UI publish the gateway's identity and
 * posts the gateway's entry for this app over the transport. The rule is ported, and
 * ClientSupportParityTest holds it to core/fixtures/client-support.json, the pairs
 * core/test/client-support.test.js and the iPhone's ClientSupportParityTests read. The
 * gateway owns every value the prompt shows: the minimum and the link come from its
 * hello, so nothing about the gateway is here.
 */
object ClientSupport {
    const val SPEC = "spec/client-support.json"

    /** This client's key in the spec's links. */
    const val PLATFORM = "android"

    class Spec(json: JSONObject) {
        val messageName: String = json.getString("messageName")
        val script: String = json.getJSONArray("script").let { lines -> (0 until lines.length()).joinToString("\n") { lines.getString(it) } }
        val maxText: Int = json.getInt("maxText")
        val maxLink: Int = json.getInt("maxLink")
        val maxCapabilities: Int = json.getInt("maxCapabilities")
        val unversioned: String = json.getString("unversioned")
        val links: Map<String, String> = json.getJSONObject("links").let { o -> o.keys().asSequence().associateWith { o.getString(it) } }
        private val notice = json.getJSONObject("notice")
        val noticeId: String = notice.getString("id")
        val tone: String = notice.getString("tone")
        val command: String = notice.getString("command")
        val message: String = notice.getString("message")
        val detail: String = notice.getString("detail")
        val actionLabel: String = notice.getString("actionLabel")

        companion object {
            fun bundled(assets: AssetManager): Spec = Spec(JSONObject(BundledSpec.text(assets, SPEC)))
        }
    }

    /** The gateway's entry for this app, as the rule reads it. */
    data class Support(
        val id: String,
        val minVersion: String,
        val capabilities: List<String>,
        val installUrl: String,
        val releasesUrl: String,
    )

    /** The decision: the notice to raise and the link its button opens. */
    data class Prompt(val id: String, val url: String, val tone: String, val message: String, val detail: String, val action: NoticeAction)

    /** A string within [max] UTF-16 units, the unit the page script and the desktop count in. */
    private fun text(value: Any?, max: Int): String? = (value as? String)?.takeIf { it.isNotEmpty() && it.length <= max }

    /** The link as sent, when it is an https URL within the bound. */
    private fun https(value: Any?, spec: Spec): String? {
        val raw = text(value, spec.maxLink) ?: return null
        return try {
            val uri = URI(raw)
            if (uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrEmpty()) raw else null
        } catch (e: Exception) {
            null
        }
    }

    /**
     * What the page script posted, read defensively because it comes from a page this app
     * does not own: the entry, or null for an absent, partial or malformed one. The same
     * rule as readSupport in core/client-support.js.
     */
    fun read(body: JSONObject?, spec: Spec): Support? {
        if (body == null || body.opt("type") != "support") return null
        val s = body.opt("support") as? JSONObject ?: return null
        val id = text(s.opt("id"), spec.maxText) ?: return null
        val minVersion = text(s.opt("minVersion"), spec.maxText)?.takeIf { Releases.parse(it) != null } ?: return null
        val installUrl = https(s.opt("installUrl"), spec) ?: return null
        val releasesUrl = https(s.opt("releasesUrl"), spec) ?: return null
        val raw = s.opt("capabilities") as? JSONArray
        val capabilities = if (raw == null) emptyList() else (0 until raw.length()).mapNotNull { text(raw.opt(it), spec.maxText) }.take(spec.maxCapabilities)
        return Support(id, minVersion, capabilities, installUrl, releasesUrl)
    }

    /**
     * The prompt, or null when there is nothing to say: no entry, a running version this
     * app cannot read, a build run from source, or one at or above the minimum. The same
     * rule as prompt in core/client-support.js.
     */
    fun prompt(current: String, support: Support?, platform: String, spec: Spec, product: String): Prompt? {
        if (support == null || Releases.parse(current) == null || current == spec.unversioned) return null
        if (Releases.compare(current, support.minVersion) >= 0) return null
        val url = when (spec.links[platform]) {
            "installUrl" -> support.installUrl
            "releasesUrl" -> support.releasesUrl
            else -> null
        }?.takeIf { it.isNotEmpty() } ?: return null
        val values = mapOf("app" to "$product app", "current" to current, "minimum" to support.minVersion)
        fun fill(template: String) = values.entries.fold(template) { text, (key, value) -> text.replace("{$key}", value) }
        return Prompt(spec.noticeId, url, spec.tone, fill(spec.message), fill(spec.detail), NoticeAction(spec.actionLabel, spec.command))
    }
}
