package com.azuretek.claw.android

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * One of core's own pages (core/ui), hosted in a web view over the asset loader, with
 * its host installed at document start.
 *
 * The build copies core/ui and the specs it reads into the APK's assets, so the page
 * shown IS the repository's page; the asset loader serves them on its own https origin,
 * so no network is involved and the page's own CSP holds. Each page throws if it finds
 * no host, which is why the host goes in at document start: a host installed after the
 * page's first render would be a page that had already given up.
 *
 * [expose] adds the page's own host objects to [view] before the page loads. It is a
 * function rather than a map of name to object because each addJavascriptInterface call
 * then sits where its object's class is known, so lint can check that class answers on
 * @JavascriptInterface methods; through a map every object is an Any and nothing can.
 */
@SuppressLint("SetJavaScriptEnabled")
open class SharedPage(context: Context, page: String, scripts: List<String>, expose: (WebView) -> Unit, opaque: Boolean) {
    companion object {
        const val ORIGIN = "https://appassets.androidplatform.net"
        const val ASSET_ROOT = "/assets/"

        fun url(page: String): String = ORIGIN + ASSET_ROOT + page

        /** The interface the page's departure answers on. */
        const val DEPARTURE_NAME = "chelaSurface"

        /**
         * The longest a departure is waited for, the desktop's SURFACE_LEAVE_CEILING_MS: a
         * page that never answers is taken away rather than left on screen.
         */
        const val LEAVE_CEILING_MS = 1000L

        /** Ask ui/surface.js to play the page's own departure; answers whether it was asked. */
        val LEAVE: String = """
            (function () {
              try {
                var surface = window.clawSurface;
                var host = window.$DEPARTURE_NAME;
                if (!surface || typeof surface.leave !== 'function' || !host) { return false; }
                var gone = function () { try { host.left(); } catch (e) {} };
                surface.leave().then(gone, gone);
                return true;
              } catch (e) { return false; }
            })()
        """.trimIndent()
    }

    val view: WebView = WebView(context)

    /** Told when the page's document has loaded, which the boot marker counts as a boot that finished. */
    var onLoaded: () -> Unit = {}

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var departed: (() -> Unit)? = null

    /** Whether this page has been asked to leave, so a second ask does not start a second departure. */
    var leaving: Boolean = false
        private set

    init {
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        if (!opaque) view.setBackgroundColor(Color.TRANSPARENT)
        expose(view)
        view.addJavascriptInterface(Departure(), DEPARTURE_NAME)
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler(ASSET_ROOT, WebViewAssetLoader.AssetsPathHandler(context))
            .build()
        val strong = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        if (strong) for (script in scripts) WebViewCompat.addDocumentStartJavaScript(view, script, setOf(ORIGIN))
        view.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? =
                if (request == null) null else loader.shouldInterceptRequest(request.url)

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                // The weaker path, for a web view with no document-start scripts: the same
                // scripts, as early as this delegate can run them.
                if (!strong) for (script in scripts) view?.evaluateJavascript(script, null)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                onLoaded()
            }
        }
        view.loadUrl(url(page))
    }

    /** Run [script] in the page, on the main thread. */
    fun evaluate(script: String) {
        view.post { view.evaluateJavascript(script, null) }
    }

    /**
     * Play the page's own departure, then [done]: the desktop's leaveSurface(). The page
     * owns the timing, because its stylesheet declares the duration and it reads the
     * reduced-motion preference itself, so the host asks rather than working out how long
     * to wait. Every non-answer means gone now: a page with no clawSurface, one that throws,
     * or no answer inside [LEAVE_CEILING_MS]. Removing the view on the tick of the press is
     * what made a surface vanish in one frame here, half a transition ("What counts as a
     * transition" in core/ui/CONVENTIONS.md).
     */
    fun leave(done: () -> Unit) {
        if (leaving) return
        leaving = true
        var finished = false
        val finish = Runnable {
            if (finished) return@Runnable
            finished = true
            departed = null
            done()
        }
        departed = { main.post(finish) }
        main.postDelayed(finish, LEAVE_CEILING_MS)
        view.evaluateJavascript(LEAVE) { answer -> if (answer != "true") main.post(finish) }
    }

    private inner class Departure {
        @JavascriptInterface
        fun left() {
            departed?.invoke()
        }
    }

    open fun destroy() {
        main.removeCallbacksAndMessages(null)
        view.destroy()
    }
}

/**
 * The shared Settings page (core/ui/settings.html), answered by [SettingsHost].
 *
 * The page is the whole screen when there is nothing behind it ([asPage], this client's
 * version of the desktop's first run and the iPhone's settings-as-the-app) and a
 * surface over the gateway page otherwise, drawing its own scrim on a transparent web
 * view. [tab] is the panel it opens on: a revoked session opens it on the gateways tab,
 * where the reader re-pairs or replaces the token.
 */
class SettingsSurface(context: Context, val host: SettingsHost, val asPage: Boolean, val tab: String?) :
    SharedPage(context, "ui/settings.html", listOf(SettingsHost.bootstrap(asPage, tab)), { it.addJavascriptInterface(host, SettingsHost.INTERFACE_NAME) }, opaque = asPage) {
    companion object {
        const val TAG = "settings-surface"
    }

    init {
        view.tag = TAG
        view.contentDescription = TAG
        host.deliver = { evaluate(it) }
    }

    override fun destroy() {
        host.deliver = {}
        host.close()
        super.destroy()
    }
}

/**
 * The shared About page (core/ui/about.html), answered by [AboutHost], opened from
 * Settings' own About link: this client has no menu bar to reach it from, as on the
 * iPhone.
 */
class AboutSurface(context: Context, val host: AboutHost, identityScript: String) :
    SharedPage(context, "ui/about.html", listOfNotNull(AboutHost.script, identityScript.ifEmpty { null }), { it.addJavascriptInterface(host, AboutHost.INTERFACE_NAME) }, opaque = false) {
    companion object {
        const val TAG = "about-surface"
    }

    init {
        view.tag = TAG
        view.contentDescription = TAG
    }
}
