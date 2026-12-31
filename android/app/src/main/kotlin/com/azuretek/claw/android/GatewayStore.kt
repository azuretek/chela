package com.azuretek.claw.android

import android.content.Context
import android.content.Intent
import java.util.UUID
import org.json.JSONObject

/**
 * The gateway list this device holds, its credentials, and the only thing that writes
 * either. The Android counterpart of the iPhone's GatewayStore and SettingsCredentials.
 *
 * The rules for what adding, editing and removing do to the list are NOT here: they are
 * [ConfigModel], the port of core/config-model.js proven against the shared fixture.
 * This file is the part that is this platform's: the list is one JSON value in
 * SharedPreferences (a small preference, not a document, and not a secret), and each
 * gateway's token and password are kept against its id in the Keystore-backed
 * [SecureStore]. The page that edits both is the shared Settings surface, through
 * [SettingsHost]; it can set or clear a credential and learn whether one exists, and
 * nothing reads one back except the install statement that hands the token to the
 * Control UI at connect time.
 *
 * There is no default gateway: an unconfigured install has none, and the app opens
 * Settings to ask for one rather than loading a guess.
 *
 * A DEBUG build may be launched pointed at a gateway (`claw-gateway-url`, with
 * `claw-seed-token` and `claw-seed-bootstrap-token`), the iPhone's `-claw-gateway-url`
 * and `OPENCLAW_SEED_TOKEN` seam and the one the instrumented tests use. Such a run
 * holds its list in memory only, so a launch never overwrites what Settings stored, and
 * a release build ignores the extras entirely, so no intent can point a shipped app
 * anywhere.
 */
class GatewayStore(context: Context, private val secure: SecureStore = SecureStore(context)) {
    companion object {
        const val EXTRA_GATEWAY_URL = "claw-gateway-url"
        const val EXTRA_SEED_TOKEN = "claw-seed-token"
        const val EXTRA_SEED_BOOTSTRAP_TOKEN = "claw-seed-bootstrap-token"
        const val PREFS = "chela.gateway"
        private const val CONFIG_KEY = "config"
        val FIELDS = listOf("token", "password")

        /** The Keystore field recording a gateway paired with a pairing code; its value is a marker, not a credential. */
        const val PAIRED_DEVICE = "paired-device"

        /** Where a gateway's credential lives in the Keystore-backed store, the iPhone's Keychain account shape. */
        fun credentialKey(gatewayId: String, field: String): String = "gateway:$gatewayId:$field"

        /** The id a launched-with gateway carries, stable for one address so the seeded token finds it. */
        fun launchId(url: String): String = "launch-" + url.trim()
    }

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private var seeded: Config? = null

    /** A setup code a debug run was launched with, held for this run only and never stored. */
    var bootstrapToken: String? = null
        private set

    var config: Config = load()
        private set

    /** Told after every write, so the Settings page re-reads and the shell follows the active gateway. */
    var onChange: () -> Unit = {}

    val gateways: List<Gateway> get() = config.gateways
    val activeGateway: Gateway? get() = ConfigModel.active(config)
    val hasGateway: Boolean get() = config.gateways.isNotEmpty()

    // MARK: the list

    /** Store a new gateway, or answer null when the address is not one this app can load; nothing is stored then. */
    fun add(label: String, raw: String): Gateway? {
        val parsed = Gateway.parse(raw, UUID.randomUUID().toString()) ?: return null
        val (next, entry) = ConfigModel.add(config, label, parsed.url, parsed.id)
        write(next)
        return entry
    }

    /** Edit a gateway; an address that does not parse is refused rather than stored over one that works. */
    fun update(id: String, label: String?, raw: String?): Boolean {
        var url: String? = null
        if (raw != null) url = (Gateway.parse(raw, id) ?: return false).url
        write(ConfigModel.update(config, id, label, url))
        return true
    }

    /** Remove a gateway and its credentials: a secret kept for a row that is gone is kept for no one. */
    fun remove(id: String) {
        write(ConfigModel.remove(config, id))
        for (field in FIELDS) secure.clear(credentialKey(id, field))
        secure.clear(credentialKey(id, PAIRED_DEVICE))
        pairingTokens.remove(id)
    }

    fun setActive(id: String) = write(ConfigModel.setActive(config, id))

    /** The Behaviour tab's one switch: whether the gateway page puts the client-context block on prompts. */
    fun setPromptMetadata(enabled: Boolean) {
        if (config.promptMetadata != enabled) write(config.copy(promptMetadata = enabled))
    }

    // MARK: credentials, write-only to the page

    /** Set or, with an empty value, clear one credential; false when the Keystore refused it. */
    fun setCredential(gatewayId: String, field: String, value: String): Boolean {
        val trimmed = value.trim()
        val ok = if (trimmed.isEmpty()) secure.clear(credentialKey(gatewayId, field)) else secure.set(credentialKey(gatewayId, field), trimmed)
        if (ok) onChange()
        return ok
    }

    fun hasCredential(gatewayId: String, field: String): Boolean = secure.has(credentialKey(gatewayId, field))

    /** The stored token, decrypted for the one install statement that needs it. */
    fun token(gatewayId: String): String? = secure.read(credentialKey(gatewayId, "token"))?.takeIf { it.isNotEmpty() }

    /** Whether a gateway can be signed in to at all: the iPhone loads the Control UI only for one that holds a credential. */
    // A gateway paired with a pairing code counts too: its credential is the device token the
    // page keeps (core/spec/pairing-code.json), so there is no token here and the Control UI is
    // still the page to show.
    fun holdsCredential(gateway: Gateway): Boolean =
        FIELDS.any { hasCredential(gateway.id, it) } || hasCredential(gateway.id, PAIRED_DEVICE)

    // MARK: pairing codes

    /** Bootstrap tokens from pairing codes, one per gateway, held in memory for its next load alone. */
    private val pairingTokens = mutableMapOf<String, Pair<String, Long?>>()

    /** Holds a pairing code's token for this gateway's next load, and records the gateway as a paired device. */
    fun holdPairingToken(gatewayId: String, token: String, expiresAtMs: Long?) {
        pairingTokens[gatewayId] = token to expiresAtMs
        secure.set(credentialKey(gatewayId, PAIRED_DEVICE), "1")
        onChange()
    }

    /** The token for this gateway's load, once: taken here, so a later load never carries it again. */
    fun takePairingToken(gatewayId: String, nowMs: Long = System.currentTimeMillis()): String? {
        val held = pairingTokens.remove(gatewayId) ?: return null
        val expiresAtMs = held.second
        return if (expiresAtMs != null && expiresAtMs <= nowMs) null else held.first
    }

    fun hasPairingToken(gatewayId: String): Boolean = pairingTokens.containsKey(gatewayId)

    // MARK: the debug seam

    /** Debug builds only: the gateway, token and setup code a test or a capture launched this run with. */
    fun seedFromLaunch(intent: Intent?, debug: Boolean = BuildConfig.DEBUG) {
        if (!debug || intent == null) return
        val raw = intent.getStringExtra(EXTRA_GATEWAY_URL)?.trim()
        if (raw.isNullOrEmpty()) return
        val gateway = Gateway.parse(raw, launchId(raw)) ?: return
        seeded = Config(listOf(gateway), gateway.id, emptyMap(), promptMetadata = false, autoUpdate = true)
        config = seeded!!
        intent.getStringExtra(EXTRA_SEED_TOKEN)?.let { if (it.isNotEmpty()) secure.set(credentialKey(gateway.id, "token"), it) }
        bootstrapToken = intent.getStringExtra(EXTRA_SEED_BOOTSTRAP_TOKEN)?.takeIf { it.isNotEmpty() }
    }

    // MARK: persistence

    private fun write(next: Config) {
        config = next
        if (seeded != null) {
            seeded = next
        } else {
            // commit rather than apply: the shell reads the active gateway straight after a connect.
            prefs.edit().putString(CONFIG_KEY, next.toJson().toString()).commit()
        }
        onChange()
    }

    /** The stored list, or a blank one; a value that will not decode is treated as no value at all. */
    private fun load(): Config {
        val raw = prefs.getString(CONFIG_KEY, null)
        if (raw != null) {
            try { return Config.fromJson(JSONObject(raw)) } catch (e: Exception) { /* fall through to blank */ }
        }
        return Config.blank { UUID.randomUUID().toString() }
    }
}
