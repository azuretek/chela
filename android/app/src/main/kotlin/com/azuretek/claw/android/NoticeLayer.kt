package com.azuretek.claw.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.JavascriptInterface
import android.widget.FrameLayout
import org.json.JSONArray

/**
 * The notice banner and its sweep, the desktop's own pages (core/ui/banner.html and
 * core/ui/sweep.html), hosted over every other surface of this app.
 *
 * The pages read window.clawDesktop, as they do in the desktop's banner and sweep views:
 * bannerSpec, notices (unread only: the bar draws what has not been acknowledged),
 * dismissNotice, noticeAction, markNoticesRead, onNoticesChanged, and the two bounds
 * reports that size the views. The lifecycle and the placement are the desktop's
 * refreshBanner() and layoutViews():
 *
 * - **Both views exist only while anything is unread.** A view claims every touch
 *   inside its rectangle whatever its page draws, so a bar with nothing on it would be
 *   a dead strip over the page; the views are made when the first unread notice
 *   arrives and taken away when the last one is read.
 * - **Each starts at a provisional size and takes the one its page reports**: the bar
 *   the full width by 72 CSS pixels, then exactly the card cluster, hugging the
 *   top-trailing corner 12px in; the sweep 168 by 40, then exactly its button, hanging
 *   8px under the cards 20px in. A view with no size never lays out, so it could never
 *   report the size it needs.
 */
class NoticeLayer(
    private val context: Context,
    private val store: NoticeStore,
    private val banner: BannerSpec,
    private val onAction: (String) -> Unit,
) {
    companion object {
        const val INTERFACE_NAME = "chelaNotices"
        const val BANNER_TAG = "notice-banner"
        const val SWEEP_TAG = "notice-sweep"

        /** The pages' window.clawDesktop, over the door. */
        val script: String = """
            (function () {
              var host = window.$INTERFACE_NAME;
              if (!host || window.clawDesktop) { return; }
              var changed = [];
              window.__chelaNoticesChanged = function () {
                for (var i = 0; i < changed.length; i += 1) { try { changed[i](); } catch (e) {} }
              };
              function read(text) { return Promise.resolve(JSON.parse(text)); }
              window.clawDesktop = {
                bannerSpec: function () { return read(host.bannerSpec()); },
                notices: function () { return read(host.notices()); },
                dismissNotice: function (id) { host.dismissNotice(String(id)); return Promise.resolve(); },
                noticeAction: function (command) { host.noticeAction(String(command)); return Promise.resolve(); },
                markNoticesRead: function () { host.markNoticesRead(); return Promise.resolve(); },
                bannerBounds: function (b) { host.bannerBounds(Number(b && b.width) || 0, Number(b && b.height) || 0); return Promise.resolve(); },
                sweepBounds: function (b) { host.sweepBounds(Number(b && b.width) || 0, Number(b && b.height) || 0); return Promise.resolve(); },
                onNoticesChanged: function (fn) { changed.push(fn); }
              };
            })();
        """.trimIndent()

        private const val PROVISIONAL_BAR_HEIGHT = 72.0
        private val PROVISIONAL_SWEEP = 168 to 40
    }

    private val main = Handler(Looper.getMainLooper())

    /** The token stylesheet banner.css is written against, which the desktop inserts into the same pages. */
    private val tokens = TokenCss.bundled(context.assets)
    private val density = context.resources.displayMetrics.density
    private val door = Door()
    private var root: FrameLayout? = null

    /** The bar and the sweep, while anything is unread; null otherwise. */
    var bannerPage: SharedPage? = null
        private set
    var sweepPage: SharedPage? = null
        private set

    /** The card cluster's size as the bar last reported it, in CSS pixels. */
    @Volatile var bannerSize: Pair<Double, Double> = 0.0 to 0.0
        private set
    private var sweepSize = PROVISIONAL_SWEEP

    /** Where the views go when there is something to show. */
    fun attach(root: FrameLayout) {
        this.root = root
        changed()
    }

    /** Keep the bar over a surface added after it. */
    fun raise() {
        bannerPage?.view?.bringToFront()
        sweepPage?.view?.bringToFront()
    }

    /** The store moved: make or take away the views, and have the bar re-read. */
    fun changed() {
        main.post {
            val parent = root ?: return@post
            if (store.unread().isEmpty()) {
                takeDown()
                return@post
            }
            val bar = bannerPage ?: SharedPage(context, "ui/banner.html", listOf(script, tokens.installation()), { it.addJavascriptInterface(door, INTERFACE_NAME) }, opaque = false).also {
                it.view.tag = BANNER_TAG
                it.view.contentDescription = BANNER_TAG
                bannerSize = 0.0 to 0.0
                parent.addView(it.view, FrameLayout.LayoutParams(MATCH_PARENT, px(PROVISIONAL_BAR_HEIGHT), Gravity.TOP or Gravity.END))
                bannerPage = it
            }
            if (banner.sweepWanted(store.unread()) && sweepPage == null) {
                sweepSize = PROVISIONAL_SWEEP
                sweepPage = SharedPage(context, "ui/sweep.html", listOf(script, tokens.installation()), { it.addJavascriptInterface(door, INTERFACE_NAME) }, opaque = false).also {
                    it.view.tag = SWEEP_TAG
                    it.view.contentDescription = SWEEP_TAG
                    parent.addView(it.view, FrameLayout.LayoutParams(px(sweepSize.first.toDouble()), px(sweepSize.second.toDouble()), Gravity.TOP or Gravity.END))
                }
                layoutSweep()
            }
            raise()
            bar.view.evaluateJavascript("window.__chelaNoticesChanged && window.__chelaNoticesChanged()", null)
        }
    }

    private fun takeDown() {
        val parent = root
        bannerPage?.let { parent?.removeView(it.view); it.destroy() }
        sweepPage?.let { parent?.removeView(it.view); it.destroy() }
        bannerPage = null
        sweepPage = null
        bannerSize = 0.0 to 0.0
    }

    fun destroy() {
        main.removeCallbacksAndMessages(null)
        takeDown()
    }

    private fun px(css: Double): Int = Math.ceil(css * density).toInt()

    private fun layoutBanner(width: Double, height: Double) {
        val bar = bannerPage ?: return
        // A height with no width is a measurement taken in a viewport too small to
        // measure in (the desktop's 2026-09-20 one-way collapse), so it is not adopted;
        // an empty cluster is the page's own answer, and the views come down with the
        // store rather than on it.
        if (width <= 0 || height <= 0) return
        bannerSize = minOf(width, 560.0) to minOf(height, 600.0)
        val params = bar.view.layoutParams as FrameLayout.LayoutParams
        params.width = px(bannerSize.first)
        params.height = px(bannerSize.second)
        params.rightMargin = px(12.0)
        bar.view.layoutParams = params
        layoutSweep()
    }

    private fun layoutSweep() {
        val sweep = sweepPage ?: return
        val params = sweep.view.layoutParams as FrameLayout.LayoutParams
        params.width = px(sweepSize.first.toDouble())
        params.height = px(sweepSize.second.toDouble())
        params.topMargin = if (bannerSize.second > 0) px(bannerSize.second + 8) else px(PROVISIONAL_BAR_HEIGHT + 8)
        params.rightMargin = px(20.0)
        sweep.view.layoutParams = params
    }

    private inner class Door {
        @JavascriptInterface
        fun bannerSpec(): String = banner.forPages().toString()

        @JavascriptInterface
        fun notices(): String {
            val out = JSONArray()
            for (notice in store.unread()) out.put(notice.toJson())
            return out.toString()
        }

        @JavascriptInterface
        fun dismissNotice(id: String) {
            main.post { store.dismiss(id) }
        }

        @JavascriptInterface
        fun noticeAction(command: String) {
            main.post { onAction(command) }
        }

        @JavascriptInterface
        fun markNoticesRead() {
            main.post { store.markAllRead() }
        }

        @JavascriptInterface
        fun bannerBounds(width: Double, height: Double) {
            main.post { layoutBanner(width, height) }
        }

        @JavascriptInterface
        fun sweepBounds(width: Double, height: Double) {
            main.post {
                if (width <= 0 || height <= 0) return@post
                sweepSize = minOf(400, Math.ceil(width).toInt()) to minOf(200, Math.ceil(height).toInt())
                layoutSweep()
            }
        }
    }
}
