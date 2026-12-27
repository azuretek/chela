package com.azuretek.claw.android

import android.content.Context
import android.graphics.Rect
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.webkit.WebView

/**
 * The gateway page's web view: a WebView that holds back its floating selection toolbar
 * while the Control UI's own selection toolbar is up over a passage that is not editable.
 *
 * The web view starts a floating ActionMode for a selection and fills its menu (Copy,
 * Share, Select all, Web search and the text classifier's items) in the callback. This
 * wraps that callback and empties the menu after the web view filled it, every time it
 * is filled, so the floating toolbar has nothing to show. The ActionMode itself is
 * still started, because the web view clears the selection when it cannot start one, so
 * the selection, its handles and the page's own toolbar stay. In an editable field the
 * report says editable and the menu is the web view's own, so Paste and the rest stay.
 *
 * The page's toolbar can arrive just after the floating toolbar was shown, so a report
 * that changes the answer invalidates the live ActionMode and the menu is filled, and
 * emptied or not, again.
 */
class GatewayWebView(context: Context) : WebView(context) {
    /** The page's last report, null until it posts one ([SelectionMenu]). */
    var selectionReport: SelectionMenu.Report? = null
        set(value) {
            val was = suppressesSystemMenu
            field = value
            if (was != suppressesSystemMenu) floating?.invalidate()
        }

    /** True while the floating selection toolbar is held back. */
    val suppressesSystemMenu: Boolean get() = !SelectionMenu.systemMenuAllowed(selectionReport)

    private var floating: ActionMode? = null

    override fun startActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? =
        if (callback != null && type == ActionMode.TYPE_FLOATING) super.startActionMode(Held(callback), type)
        else super.startActionMode(callback, type)

    private inner class Held(private val inner: ActionMode.Callback) : ActionMode.Callback2() {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            val created = inner.onCreateActionMode(mode, menu)
            if (created) {
                floating = mode
                hold(menu)
            }
            return created
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            val changed = inner.onPrepareActionMode(mode, menu)
            return hold(menu) || changed
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean = inner.onActionItemClicked(mode, item)

        override fun onDestroyActionMode(mode: ActionMode) {
            if (floating === mode) floating = null
            inner.onDestroyActionMode(mode)
        }

        override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
            if (inner is ActionMode.Callback2) inner.onGetContentRect(mode, view, outRect) else super.onGetContentRect(mode, view, outRect)
        }

        private fun hold(menu: Menu): Boolean {
            if (!suppressesSystemMenu || menu.size() == 0) return false
            menu.clear()
            return true
        }
    }
}
