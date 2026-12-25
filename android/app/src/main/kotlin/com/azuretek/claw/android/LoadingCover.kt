package com.azuretek.claw.android

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject

/**
 * The shared loading screen, core/ui/loading.html, as the cover over the gateway page.
 *
 * The same page the desktop and the iPhone (LoadingSurface.swift) draw while a connect
 * is in flight, and the surface a client that is not connected shows instead of a
 * gateway page: its failed state carries Try again. The page reads window.clawDesktop
 * (getState, progress, onStateChanged, onProgress, reconnect), and this answers it over
 * a JavascriptInterface installed at document start, the way AboutHost answers About.
 *
 * The bar is computed here and pushed, as the desktop's main process and the iPhone's
 * LoadingSurface do: [Progress], the shared curve, over the furthest load milestone the
 * session has reported ([reached]) and the time since, four times a second while the
 * cover is up. The line under the bar is pushed with it: [Quips], read from the bundled
 * core/spec/quips.json and rotated on the wall clock from a seeded start, as the desktop's
 * tick and the iPhone's LoadingSurface rotate it.
 */
@SuppressLint("SetJavaScriptEnabled")
class LoadingCover(context: Context, private val label: String, private val url: String, private val reconnect: () -> Unit) {
    private val curve = Progress.bundled(context.assets)
    private val quips = Quips.bundled(context.assets)
    private val quipOffset = quips.startAt()
    private val ticker = android.os.Handler(android.os.Looper.getMainLooper())
    private var lastPushed: String? = null

    /** The furthest load milestone reached, and when, for the shared curve. */
    var milestone: String = curve.start
        private set
    private var milestoneAt: Long = android.os.SystemClock.uptimeMillis()

    /** The bar's value and the line under it now, as the page reads them. */
    fun progress(): JSONObject {
        val value = JSONObject().put(
            "percent",
            curve.percent(milestone, (android.os.SystemClock.uptimeMillis() - milestoneAt).toDouble(), failed),
        )
        quips.lineAt(System.currentTimeMillis(), quipOffset)?.let { value.put("quip", it) }
        return value
    }

    /** A milestone the load reached; one that is not further along than the last is ignored. */
    fun reached(name: String) {
        if (!curve.isAhead(name, milestone)) return
        milestone = name
        milestoneAt = android.os.SystemClock.uptimeMillis()
        push()
    }

    private fun push() {
        val value = progress().toString()
        if (value == lastPushed) return
        lastPushed = value
        view.evaluateJavascript("window.__chelaLoadingProgress && window.__chelaLoadingProgress($value)", null)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!isUp) return
            push()
            ticker.postDelayed(this, 250)
        }
    }

    companion object {
        const val TAG = "loading-cover"
        const val INTERFACE_NAME = "chelaLoading"
        const val ORIGIN = "https://appassets.androidplatform.net"
        const val PAGE = ORIGIN + "/assets/ui/loading.html"

        val script: String = """
            (function () {
              var host = window.$INTERFACE_NAME;
              if (!host || window.clawDesktop) { return; }
              var changed = [];
              var progressed = [];
              window.__chelaLoadingChanged = function () {
                for (var i = 0; i < changed.length; i += 1) { try { changed[i](); } catch (e) {} }
              };
              window.__chelaLoadingProgress = function (value) {
                for (var i = 0; i < progressed.length; i += 1) { try { progressed[i](value); } catch (e) {} }
              };
              window.clawDesktop = {
                getState: function () { return Promise.resolve(JSON.parse(host.state())); },
                progress: function () { return Promise.resolve(JSON.parse(host.progress())); },
                onProgress: function (fn) { progressed.push(fn); },
                onStateChanged: function (fn) { changed.push(fn); },
                reconnect: function () { host.reconnect(); return Promise.resolve(); }
              };
            })();
        """.trimIndent()
    }

    @Volatile var failed: Boolean = false
        private set

    val view: WebView = WebView(context).apply {
        tag = TAG
        contentDescription = TAG
        settings.javaScriptEnabled = true
        addJavascriptInterface(Door(), INTERFACE_NAME)
        webViewClient = Client(context)
    }

    init {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(view, script, setOf(ORIGIN))
        }
        view.loadUrl(PAGE)
    }

    /** Waiting for the gateway. */
    fun connecting() {
        failed = false
        milestone = curve.start
        milestoneAt = android.os.SystemClock.uptimeMillis()
        view.visibility = View.VISIBLE
        changed()
        ticker.removeCallbacks(tick)
        ticker.post(tick)
    }

    /** Stopped waiting: the page shows Try again. */
    fun fail() {
        failed = true
        view.visibility = View.VISIBLE
        changed()
        push()
    }

    /** The gateway page is the surface now. */
    fun lift() {
        reached(curve.done)
        ticker.removeCallbacks(tick)
        view.visibility = View.GONE
    }

    val isUp: Boolean get() = view.visibility == View.VISIBLE

    private fun changed() {
        view.evaluateJavascript("window.__chelaLoadingChanged && window.__chelaLoadingChanged()", null)
    }

    private inner class Door {
        @JavascriptInterface
        fun state(): String {
            val gateway = JSONObject().put("id", "active").put("label", label).put("url", url)
            return JSONObject()
                .put("gateways", JSONArray().put(gateway))
                .put("activeGatewayId", "active")
                .put("connection", JSONObject().put("phase", if (failed) "failed" else "connecting"))
                .toString()
        }

        @JavascriptInterface
        fun progress(): String = this@LoadingCover.progress().toString()

        @JavascriptInterface
        fun reconnect() {
            view.post { this@LoadingCover.reconnect() }
        }
    }

    private inner class Client(context: Context) : WebViewClient() {
        private val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
            .build()

        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? =
            if (request == null) null else loader.shouldInterceptRequest(request.url)

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) view?.evaluateJavascript(script, null)
        }
    }
}
