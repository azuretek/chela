package com.azuretek.claw.android

import android.content.res.AssetManager
import org.json.JSONObject

/**
 * The phone's own text-selection toolbar over the gateway page, and when it is held back.
 *
 * The Control UI draws its own selection toolbar over a selected chat passage (Copy, Add
 * to chat, Ask in side chat, New session), and the web view's floating selection toolbar
 * was drawn over it at the same time: two menus for one selection. The page cannot turn
 * the system toolbar off; the web view can.
 *
 * core/spec/selection-menu.json is the one owner of the script that reports the
 * selection's two facts (is it editable, is the page's toolbar up) and of the decision
 * cases. This client bundles that file, installs the script at document start, keeps the
 * page's last [Report] on [GatewayWebView] and answers the cases with [systemMenuAllowed],
 * the same answer core/selection-menu.js and the iPhone's SelectionMenu give.
 * SelectionMenuParityTest holds it to the spec; SelectionMenuTest proves it on a device.
 */
class SelectionMenu(spec: JSONObject) {
    companion object {
        const val SPEC = "spec/selection-menu.json"

        fun bundled(assets: AssetManager): SelectionMenu = SelectionMenu(JSONObject(BundledSpec.text(assets, SPEC)))

        /**
         * Whether the platform's own selection toolbar may be shown: held back only while
         * the page's toolbar is up over a selection that is not in an editable field, and
         * left alone when the page has said nothing.
         */
        fun systemMenuAllowed(report: Report?): Boolean = report == null || report.editable || !report.toolbar
    }

    /** What the page last said about its selection. */
    data class Report(val editable: Boolean, val toolbar: Boolean) {
        companion object {
            /** The report out of a message body; null for anything that is not one. */
            fun from(body: Any?): Report? {
                val fields = body as? JSONObject ?: return null
                val editable = fields.opt("editable") as? Boolean ?: return null
                val toolbar = fields.opt("toolbar") as? Boolean ?: return null
                return Report(editable, toolbar)
            }
        }
    }

    val messageName: String = spec.getString("messageName")
    val toolbarMarker: String = spec.getString("toolbarMarker")

    /** The script, exactly as the spec holds it. */
    val script: String = spec.getJSONArray("script").let { s -> (0 until s.length()).joinToString("\n") { s.getString(it) } }
}
