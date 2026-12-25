package com.azuretek.claw.android

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * The gateway address with a credential merged into its fragment, ported from
 * core/gateway-url.js.
 *
 * The Control UI reads a token from the URL fragment during boot, stores it for that
 * gateway and strips it from the address bar, and the fragment is the documented
 * preference over a query because a fragment never reaches a request log or a Referer
 * header. This client hands its stored token over on the native global instead
 * (NativeControlAuth), so the fragment carries only a setup-code bootstrap token, the
 * one credential the page reads from nowhere else, in a debug run seeded with one.
 *
 * GatewayUrlParityTest holds this port to core/fixtures/gateway-url.json, the same
 * golden cases core/test/fixtures.test.js and GatewayURLParityTests.swift assert. The
 * two behaviours a port gets wrong are the ones that file pins: an existing fragment is
 * kept and only the one key is set, and an address that will not parse is handed back
 * untouched rather than thrown, because the caller's next move is to load it and let
 * the real navigation fail with a real error.
 */
object GatewayUrl {
    /** [rawUrl] with `#token=<token>` merged into its fragment. */
    fun withTokenHandoff(rawUrl: String, token: String?): String = withFragmentHandoff(rawUrl, "token", token)

    /** [rawUrl] with `#bootstrapToken=<token>` merged into its fragment: the setup code, not the connect token. */
    fun withBootstrapHandoff(rawUrl: String, token: String?): String = withFragmentHandoff(rawUrl, "bootstrapToken", token)

    /** The one owner of the merge rule both handoffs share, so the two keys cannot drift apart. */
    private fun withFragmentHandoff(rawUrl: String, key: String, value: String?): String {
        // An empty token is no token, INCLUDING when the address already has a fragment.
        if (value.isNullOrEmpty()) return rawUrl
        val hash = rawUrl.indexOf('#')
        var base = if (hash >= 0) rawUrl.substring(0, hash) else rawUrl
        val fragment = if (hash >= 0) rawUrl.substring(hash + 1) else ""
        // What `new URL(...)` throwing means here: an address with no scheme and host
        // is not one a web view could load, so it is handed back as it was given.
        val uri = try { URI(base) } catch (e: Exception) { return rawUrl }
        if (uri.scheme.isNullOrEmpty() || uri.host.isNullOrEmpty()) return rawUrl
        // A web address with no path is serialized with one, as the URL class does.
        if (uri.rawPath.isNullOrEmpty() && uri.scheme.lowercase() in setOf("http", "https", "ws", "wss")) {
            val query = base.indexOf('?')
            base = if (query >= 0) base.substring(0, query) + "/" + base.substring(query) else "$base/"
        }
        val pairs = fragmentPairs(fragment) ?: return rawUrl
        val index = pairs.indexOfFirst { it.first == key }
        // In place, as URLSearchParams.set does, so a reconnect never appends a second value.
        if (index >= 0) pairs[index] = key to value else pairs.add(key to value)
        return base + "#" + pairs.joinToString("&") { formEncode(it.first) + "=" + formEncode(it.second) }
    }

    /** The fragment as decoded key and value pairs, in order; a pair with no = is a key with an empty value. */
    private fun fragmentPairs(fragment: String): MutableList<Pair<String, String>>? = try {
        fragment.split('&').filter { it.isNotEmpty() }.map { pair ->
            val separator = pair.indexOf('=')
            if (separator < 0) formDecode(pair) to "" else formDecode(pair.substring(0, separator)) to formDecode(pair.substring(separator + 1))
        }.toMutableList()
    } catch (e: IllegalArgumentException) {
        null
    }

    /** application/x-www-form-urlencoded, which is what URLSearchParams writes: a space is +, and only * - . _ and alphanumerics stay bare. */
    private fun formEncode(text: String): String = URLEncoder.encode(text, "UTF-8")

    private fun formDecode(text: String): String = URLDecoder.decode(text, "UTF-8")
}
