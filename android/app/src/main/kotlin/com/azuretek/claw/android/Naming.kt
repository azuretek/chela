package com.azuretek.claw.android

import android.content.res.AssetManager
import org.json.JSONObject

/**
 * What this product is called, read from the bundled core/spec/naming.json.
 *
 * The spec is the one owner of the product name, so nothing a person reads is
 * written into Kotlin. This client reads the file at runtime rather than mirroring
 * the value, which is the shape every spec is moving to.
 */
object Naming {
    /** This client's shorthand, the name the identity it publishes carries. */
    fun client(assets: AssetManager): String = try {
        JSONObject(BundledSpec.text(assets, "spec/naming.json"))
            .optJSONObject("clients")?.optJSONObject("android")?.optString("shorthand").orEmpty()
    } catch (e: Exception) {
        ""
    }

    fun product(assets: AssetManager): String = try {
        JSONObject(BundledSpec.text(assets, "spec/naming.json")).optString("product")
    } catch (e: Exception) {
        ""
    }
}
