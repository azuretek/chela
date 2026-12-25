package com.azuretek.claw.android

import android.content.res.AssetManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * The gateway token handed to the Control UI on the window global it reads at boot,
 * ported from core/native-control-auth.js.
 *
 * The Control UI reads window.__OPENCLAW_NATIVE_CONTROL_AUTH__ synchronously while it
 * starts, before it opens its socket, then deletes it. So this client sets it at
 * document start, with the token read from the Keystore-backed [SecureStore] at connect
 * time, and the credential never rides on the navigation URL. The global's name, the
 * client mode and the operator scopes come from core/spec/native-control-auth.json,
 * bundled and read through [BundledSpec]; the descriptor's per-client facts are this
 * client's own.
 *
 * NativeControlAuthParityTest holds the object and the install statement to
 * core/fixtures/native-control-auth.json, the cases core/test/native-control-auth.test.js
 * and NativeControlAuthParityTests.swift assert.
 */
class NativeControlAuth(spec: JSONObject) {
    companion object {
        const val SPEC = "spec/native-control-auth.json"

        /** This client's id in the gateway client registry, which the spec names for Android. */
        const val CLIENT_ID = "openclaw-android"
        const val PLATFORM = "android"
        const val DEVICE_FAMILY = "Android"

        fun bundled(assets: AssetManager): NativeControlAuth = NativeControlAuth(JSONObject(BundledSpec.text(assets, SPEC)))

        private fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }
    }

    val global: String = spec.getString("global")
    val mode: String = spec.getString("mode")
    val scopes: List<String> = spec.getJSONArray("scopes").strings()

    /**
     * The handoff object as JSON text, its keys in the shared module's order. An empty
     * token hands no credential over, and a descriptor missing any of its facts is left
     * out rather than half sent, because the page drops a partial one anyway.
     */
    fun objectJson(
        token: String?,
        clientId: String? = CLIENT_ID,
        platform: String? = PLATFORM,
        deviceFamily: String? = DEVICE_FAMILY,
    ): String {
        val entries = mutableListOf<Pair<String, String>>()
        if (!token.isNullOrEmpty()) entries.add("token" to JsonText.quote(token))
        if (!clientId.isNullOrEmpty() && !platform.isNullOrEmpty() && !deviceFamily.isNullOrEmpty()) {
            entries.add(
                "client" to JsonText.obj(
                    listOf(
                        "id" to JsonText.quote(clientId),
                        "mode" to JsonText.quote(mode),
                        "platform" to JsonText.quote(platform),
                        "deviceFamily" to JsonText.quote(deviceFamily),
                        "scopes" to JsonText.strings(scopes),
                    ),
                ),
            )
        }
        return JsonText.obj(entries)
    }

    /** The install statement: one assignment of the object onto the global, installed at document start. */
    fun installation(
        token: String?,
        clientId: String? = CLIENT_ID,
        platform: String? = PLATFORM,
        deviceFamily: String? = DEVICE_FAMILY,
    ): String = "window." + global + " = " + objectJson(token, clientId, platform, deviceFamily) + ";"
}
