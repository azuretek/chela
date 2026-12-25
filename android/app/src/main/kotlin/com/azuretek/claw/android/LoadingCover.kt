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
 * The bar's milestones and the quips are the progress work of a later step; until then
 * progress answers nothing and the page keeps its own empty bar.
 */
@SuppressLint("SetJavaScriptEnabled")
class LoadingCover(context: Context, private val label: String, private val url: String, private val reconnect: () -> Unit) {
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
              window.__chelaLoadingChanged = function () {
                for (var i = 0; i < changed.length; i += 1) { try { changed[i](); } catch (e) {} }
              };
              window.clawDesktop = {
                getState: function () { return Promise.resolve(JSON.parse(host.state())); },
                progress: function () { return Promise.resolve(null); },
                onProgress: function () {},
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
        view.visibility = View.VISIBLE
        changed()
    }

    /** Stopped waiting: the page shows Try again. */
    fun fail() {
        failed = true
        view.visibility = View.VISIBLE
        changed()
    }

    /** The gateway page is the surface now. */
    fun lift() {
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
