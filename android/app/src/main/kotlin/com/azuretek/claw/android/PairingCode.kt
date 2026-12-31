package com.azuretek.claw.android

import android.content.res.AssetManager
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Base64
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Reads a pairing code, the gateway's own setup code pasted into the shared Settings page,
 * into the Control UI address this app loads and the one-time bootstrap token it hands that
 * page. A port of readPairingCode in core/pairing-code.js.
 *
 * The format, the refusals and the copy are core/spec/pairing-code.json, which this app
 * bundles and reads at runtime, so the patterns, the scheme map and the words are the
 * spec's own. PairingCodeParityTest proves this port against core/fixtures/pairing-code.json,
 * the same golden cases core/test/pairing-code.test.js runs the shared module against.
 * Android takes the pasted code or link; the iPhone also scans it with its camera, and the
 * two are recorded as equivalent in core/spec/platforms.json.
 *
 * An answer never carries the input back, and a refusal names a reason rather than quoting
 * what was refused, so it can be shown or logged without the credential it was about.
 */
class PairingCode(private val spec: JSONObject) {
    companion object {
        const val SPEC = "spec/pairing-code.json"

        fun bundled(assets: AssetManager): PairingCode = PairingCode(JSONObject(BundledSpec.text(assets, SPEC)))

        private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991.0
    }

    /** What a code reads as. */
    sealed class Reading {
        data class Ok(val gatewayUrl: String, val bootstrapToken: String, val expiresAtMs: Long?) : Reading()
        data class Refused(val reason: String) : Reading()
    }

    private val reasons = spec.getJSONObject("reasons")
    private val schemes = spec.getJSONObject("schemes")
    private val codePattern = Regex(spec.getString("codePattern"))
    private val tokenPattern = Regex(spec.getString("tokenPattern"))

    /** The page's words for the pairing group, handed over in the host's state. */
    val copy: JSONObject get() = spec.getJSONObject("copy")

    /** The message for a refusal, in the spec's words. */
    fun message(reason: String): String {
        val errors = copy.getJSONObject("errors")
        return errors.optString(reason, "").ifEmpty { errors.getString("invalid") }
    }

    fun read(input: String, nowMs: Long): Reading {
        val invalid = Reading.Refused(reasons.getString("invalid"))
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return Reading.Refused(reasons.getString("empty"))
        if (trimmed.length > spec.getInt("maxLength")) return invalid
        val prefix = spec.getString("linkPrefix")
        val code = if (trimmed.lowercase().startsWith(prefix.lowercase())) trimmed.substring(prefix.length) else trimmed
        if (!codePattern.containsMatchIn(code)) return invalid
        val text = fromBase64Url(code) ?: return invalid
        val payload = try {
            JSONTokener(text).nextValue() as? JSONObject
        } catch (_: Exception) {
            null
        } ?: return invalid
        val gatewayUrl = (payload.opt("url") as? String)?.let { controlUiUrl(it) } ?: return invalid
        val token = payload.opt("bootstrapToken") as? String ?: return invalid
        if (!tokenPattern.containsMatchIn(token)) return invalid
        var expiresAtMs: Long? = null
        if (payload.has("expiresAtMs")) {
            val raw = payload.opt("expiresAtMs")
            val number = (raw as? Number)?.toDouble() ?: return invalid
            if (raw is Boolean || number != Math.rint(number) || Math.abs(number) > MAX_SAFE_INTEGER) return invalid
            expiresAtMs = number.toLong()
            if (expiresAtMs <= nowMs) return Reading.Refused(reasons.getString("expired"))
        }
        return Reading.Ok(gatewayUrl, token, expiresAtMs)
    }

    /** The Control UI address for a gateway WebSocket address: ws or wss only, a host, no user info. */
    fun controlUiUrl(wsUrl: String): String? {
        val uri = try {
            URI(wsUrl)
        } catch (_: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase() ?: return null
        val mapped = schemes.optString(scheme, "").ifEmpty { return null }
        val host = uri.host?.takeIf { it.isNotEmpty() }?.lowercase() ?: return null
        if (uri.rawUserInfo != null) return null
        val port = if (uri.port >= 0) ":${uri.port}" else ""
        val path = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
        return "$mapped://$host$port$path"
    }

    private fun fromBase64Url(text: String): String? {
        if (text.length % 4 == 1) return null
        val bytes = try {
            Base64.getUrlDecoder().decode(text)
        } catch (_: IllegalArgumentException) {
            return null
        }
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            null
        }
    }
}
