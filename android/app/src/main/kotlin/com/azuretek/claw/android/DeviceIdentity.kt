package com.azuretek.claw.android

import android.content.res.AssetManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * The Control UI's device keypair, kept where the web view's own storage cannot lose it,
 * ported from core/device-identity.js.
 *
 * The gateway recognises a paired device by the Ed25519 keypair the page presents, not
 * by the token, and the page keeps that keypair in localStorage under one key. This
 * client persists it in the Android Keystore through [DeviceIdentityStore], where the
 * iPhone uses its Keychain: the capture script posts the page's identity whenever it
 * changes, and the seed statement writes a persisted one back into localStorage at
 * document start, before the page reads it. The page stays the one owner of the crypto;
 * the native layer never parses the value.
 *
 * The key, the seed global, the message name and both scripts come from
 * core/spec/device-identity.json, bundled and read through [BundledSpec].
 * DeviceIdentityParityTest holds the seed statement to core/fixtures/device-identity.json.
 *
 * One difference from the Keychain is recorded rather than hidden: a Keystore key is
 * removed with the app, so what this survives is the web view's storage being cleared
 * and an in-place update, not an uninstall.
 */
class DeviceIdentity(spec: JSONObject) {
    companion object {
        const val SPEC = "spec/device-identity.json"

        fun bundled(assets: AssetManager): DeviceIdentity = DeviceIdentity(JSONObject(BundledSpec.text(assets, SPEC)))

        private fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }
    }

    val storageKey: String = spec.getString("storageKey")
    val seedGlobal: String = spec.getString("seedGlobal")
    val messageName: String = spec.getString("messageName")
    private val seed: String = spec.getJSONArray("seed").strings().joinToString("\n")

    /** The capture script, exactly as the spec holds it. */
    val captureScript: String = spec.getJSONArray("capture").strings().joinToString("\n")

    /** The persisted identity assigned to the seed global, then the seed script; none assigns null. */
    fun seedInstallation(identity: String?): String {
        val value = if (identity.isNullOrEmpty()) "null" else JsonText.quote(identity)
        return "window.$seedGlobal = $value;\n$seed"
    }
}

/** The persisted identity, encrypted under the Keystore key [SecureStore] holds. Idempotent on the value. */
class DeviceIdentityStore(private val store: SecureStore) {
    companion object {
        const val KEY = "device.identity"
    }

    fun read(): String? = store.read(KEY)?.takeIf { it.isNotEmpty() }

    fun write(identity: String): Boolean {
        val trimmed = identity.trim()
        if (trimmed.isEmpty()) return false
        if (read() == trimmed) return true
        return store.set(KEY, trimmed)
    }

    fun clear() {
        store.clear(KEY)
    }
}
