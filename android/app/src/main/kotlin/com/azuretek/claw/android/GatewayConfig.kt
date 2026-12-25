package com.azuretek.claw.android

import android.content.Context
import android.content.Intent

/**
 * The gateway this client signs in to, and its token.
 *
 * The address is plain configuration; the token lives in the Keystore-backed
 * [SecureStore] and is read only at connect time, to build the install statement that
 * hands it to the Control UI. Nothing on a page can read it back.
 *
 * The page that edits these is the shared Settings surface, which this client hosts in
 * a later step of the parity work. Until then a DEBUG build takes them from its launch
 * intent, which is the iPhone's -claw-gateway-url and OPENCLAW_SEED_TOKEN seam: the
 * extras are read once, the token goes straight into the Keystore, and a release build
 * ignores them entirely, so no intent can point a shipped app anywhere.
 */
class GatewayConfig(context: Context, private val store: SecureStore = SecureStore(context)) {
    companion object {
        const val EXTRA_GATEWAY_URL = "claw-gateway-url"
        const val EXTRA_SEED_TOKEN = "claw-seed-token"
        const val EXTRA_SEED_BOOTSTRAP_TOKEN = "claw-seed-bootstrap-token"
        const val TOKEN_KEY = "gateway.token"
        private const val PREFS = "chela.gateway"
        private const val URL_KEY = "url"
    }

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private var launchedWith: String? = null

    /** A setup code a debug run was launched with, held for this run only and never stored. */
    var bootstrapToken: String? = null
        private set

    /** The address to sign in to, or null when none is configured. */
    fun url(): String? = launchedWith ?: prefs.getString(URL_KEY, null)?.takeIf { it.isNotBlank() }

    /** The stored token, decrypted for the one install statement that needs it. */
    fun token(): String? = store.read(TOKEN_KEY)?.takeIf { it.isNotEmpty() }

    /** Debug builds only: the gateway, token and setup code a test or a capture launched this run with. */
    fun seedFromLaunch(intent: Intent?, debug: Boolean = BuildConfig.DEBUG) {
        if (!debug || intent == null) return
        val url = intent.getStringExtra(EXTRA_GATEWAY_URL)?.trim()
        if (url.isNullOrEmpty()) return
        launchedWith = url
        intent.getStringExtra(EXTRA_SEED_TOKEN)?.let { if (it.isNotEmpty()) store.set(TOKEN_KEY, it) }
        bootstrapToken = intent.getStringExtra(EXTRA_SEED_BOOTSTRAP_TOKEN)?.takeIf { it.isNotEmpty() }
    }
}
