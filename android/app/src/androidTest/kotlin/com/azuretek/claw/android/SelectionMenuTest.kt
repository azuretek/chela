package com.azuretek.claw.android

import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The selection menu on a device: the page's report reaches the gateway web view through
 * the shared script in core/spec/selection-menu.json, and the floating selection toolbar
 * the web view starts is emptied exactly while the page's own toolbar is up over a passage
 * that is not editable, the iPhone's GatewayWebView holding back its edit menu.
 */
@RunWith(AndroidJUnit4::class)
class SelectionMenuTest {
    private val assets get() = Launch.context.assets
    private val marker get() = GatewayIdentity.bundled(assets).payloadAttributes.first()
    private val spec get() = SelectionMenu.bundled(assets)

    private val page = "<p id=\"reply\">A reply worth copying</p><div id=\"composer\" contenteditable=\"true\">a draft</div>"

    private fun select(id: String) = "(function () { var node = document.getElementById('" + id + "'); var range = document.createRange(); " +
        "range.selectNodeContents(node); var s = document.getSelection(); s.removeAllRanges(); s.addRange(range); return true; })()"

    private fun toolbar(up: Boolean) = if (up) {
        "(function () { var bar = document.createElement('div'); bar.setAttribute('data-chat-selection-toolbar', ''); bar.id = 'bar'; document.body.appendChild(bar); return true; })()"
    } else {
        "(function () { var bar = document.getElementById('bar'); if (bar) bar.remove(); return true; })()"
    }

    /** A floating ActionMode the way the web view starts one, with one item, and its menu as shown. */
    private fun floatingMenuSize(view: GatewayWebView): Int {
        val callback = object : ActionMode.Callback {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean { menu.add("Copy"); return true }
            override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = false
            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean = false
            override fun onDestroyActionMode(mode: ActionMode) {}
        }
        val mode = view.startActionMode(callback, ActionMode.TYPE_FLOATING)
        assertNotNull("the floating ActionMode is still started, so the selection is kept", mode)
        val size = mode!!.menu.size()
        mode.finish()
        return size
    }

    @Test
    fun theFloatingToolbarIsEmptiedOnlyUnderThePagesOwnToolbar() {
        FakeGateway(payloadAttribute = marker, body = page).use { gateway ->
            Launch.gateway(gateway.url, "hosted-token").use { scenario ->
                val view = { a: MainActivity -> a.session!!.gatewayView }
                Launch.waitFor("the page to load", 30_000) { Launch.onMain(scenario) { a -> a.session != null } && Launch.evaluate(scenario, view, "!!document.getElementById('reply')") == "true" }

                Launch.evaluate(scenario, view, select("reply"))
                Launch.evaluate(scenario, view, toolbar(true))
                Launch.waitFor("the page to report its toolbar over a reply", 10_000) {
                    Launch.onMain(scenario) { a -> a.session!!.gatewayView.selectionReport } == SelectionMenu.Report(editable = false, toolbar = true)
                }
                assertEquals("a reply under the page's toolbar shows nothing of the system's", 0, Launch.onMain(scenario) { a -> floatingMenuSize(a.session!!.gatewayView) })

                Launch.evaluate(scenario, view, toolbar(false))
                Launch.waitFor("the page to report its toolbar gone", 10_000) {
                    Launch.onMain(scenario) { a -> a.session!!.gatewayView.selectionReport } == SelectionMenu.Report(editable = false, toolbar = false)
                }
                assertEquals("a selection the page draws no toolbar for keeps the system's menu", 1, Launch.onMain(scenario) { a -> floatingMenuSize(a.session!!.gatewayView) })

                Launch.evaluate(scenario, view, select("composer"))
                Launch.evaluate(scenario, view, toolbar(true))
                Launch.waitFor("the page to report an editable selection", 10_000) {
                    Launch.onMain(scenario) { a -> a.session!!.gatewayView.selectionReport }?.editable == true
                }
                assertEquals("an editable selection keeps the system's menu, Paste included", 1, Launch.onMain(scenario) { a -> floatingMenuSize(a.session!!.gatewayView) })
                assertEquals(spec.toolbarMarker, "[data-chat-selection-toolbar]")
            }
        }
    }
}
