package com.azuretek.claw.android

import android.content.res.AssetManager
import org.json.JSONObject

/**
 * The outbox reconcile, installed at document start on the gateway page.
 *
 * A message the Control UI queued can be left stuck on a live connection (its outbox
 * codec rewrites an in-flight row on every page load, and a refused steered send is
 * parked unretried). The script in core/spec/outbox-reconcile.json watches the page's
 * own socket and settles such a row against the gateway's record, over that socket and
 * with the page's own authority. This reads it through [BundledSpec] and installs it as
 * the file holds it; nothing of it is ported.
 *
 * OutboxReconcileParityTest holds this to the spec the desktop and the iPhone read.
 */
class OutboxReconcile(spec: JSONObject) {
    companion object {
        const val SPEC = "spec/outbox-reconcile.json"

        fun bundled(assets: AssetManager): OutboxReconcile = OutboxReconcile(JSONObject(BundledSpec.text(assets, SPEC)))
    }

    val global: String = spec.getString("global")

    /** The script, exactly as the spec holds it. */
    val script: String = spec.getJSONArray("hook").let { h -> (0 until h.length()).joinToString("\n") { h.getString(it) } }
}
