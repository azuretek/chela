package com.azuretek.claw.android

import android.content.res.AssetManager
import org.json.JSONObject

/**
 * What this product is called, read from the bundled core/spec/naming.json.
 *
 * The spec is the one owner of the product name, so nothing a person reads is
 * written into Kotlin. This client reads the file at runtime rather than mirroring
 * the value, which is the shape every spec is moving to. NamingParityTest holds the
 * reader, the launcher label and the application id to the same file the desktop
 * imports and the iPhone's NamingParityTests reads.
 */
object Naming {
    const val SPEC = "spec/naming.json"
    const val CLIENT = "android"

    private fun bundled(assets: AssetManager): JSONObject? = try {
        JSONObject(BundledSpec.text(assets, SPEC))
    } catch (e: Exception) {
        null
    }

    /** This client's shorthand, the name the identity it publishes carries. */
    fun client(spec: JSONObject): String =
        spec.optJSONObject("clients")?.optJSONObject(CLIENT)?.optString("shorthand").orEmpty()

    fun product(spec: JSONObject): String = spec.optString("product")

    /** The package name the store and every install that updates in place know this app by. */
    fun applicationId(spec: JSONObject): String =
        spec.optJSONObject("clients")?.optJSONObject(CLIENT)?.optString("applicationId").orEmpty()

    /** How this client names itself, the product and its shorthand, as clientLabel in core/naming.js builds it. */
    fun clientLabel(spec: JSONObject): String = product(spec) + " (" + client(spec) + ")"

    fun client(assets: AssetManager): String = bundled(assets)?.let { client(it) }.orEmpty()

    fun product(assets: AssetManager): String = bundled(assets)?.let { product(it) }.orEmpty()
}
