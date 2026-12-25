package com.azuretek.claw.android

import android.content.res.AssetManager
import org.json.JSONObject

/**
 * The reconnect-resume shim, installed at document start on the gateway page.
 *
 * The Control UI marks the first chat.send after a reconnect with a reserved property,
 * and the gateway strips that property only for the browser client ids, so a page that
 * connects with this app's native descriptor (openclaw-android, the same as the
 * iPhone's openclaw-ios) has its send refused, and every later send with it. The script
 * in core/spec/reconnect-resume-shim.json takes the property off that one frame and
 * leaves every other frame as the bytes it was; this reads it through [BundledSpec] and
 * installs it as the file holds it, so there is one copy of it in the tree.
 *
 * ReconnectResumeShimParityTest holds this to the spec the desktop and the iPhone read,
 * and HostedPageTest proves the stripped frame on a device against a test-served socket.
 */
class ReconnectResumeShim(spec: JSONObject) {
    companion object {
        const val SPEC = "spec/reconnect-resume-shim.json"

        fun bundled(assets: AssetManager): ReconnectResumeShim = ReconnectResumeShim(JSONObject(BundledSpec.text(assets, SPEC)))
    }

    val reservedProperty: String = spec.getString("reservedProperty")
    val method: String = spec.getString("method")
    val global: String = spec.getString("global")

    /** The script, exactly as the spec holds it. */
    val script: String = spec.getJSONArray("hook").let { h -> (0 until h.length()).joinToString("\n") { h.getString(it) } }
}
