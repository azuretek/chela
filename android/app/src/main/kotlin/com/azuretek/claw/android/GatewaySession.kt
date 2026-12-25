package com.azuretek.claw.android

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.util.Log
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.net.URI
import java.util.concurrent.Executors
import org.json.JSONObject

/**
 * Signing in to a gateway: the Control UI in a web view, under the shared loading cover,
 * with the pairing screen over both while the device waits for approval.
 *
 * The order is the iPhone's and the desktop's. Ask the address what it serves
 * ([GatewayProbe], the shared gateway-identity rule) before a web view is pointed at it;
 * install the shared scripts at document start (the client identity, the token on the
 * native global, the device identity's seed and capture, the pairing observer and the
 * login gate's watcher) over this client's transport; load the gateway's own address,
 * with no token on it; and read what the page reports. The cover comes down once the
 * page's session socket has opened and stayed open for the pairing settle window, the
 * pairing screen goes up on a pairing close and drives the reconnect cadence, and the
 * page's own login gate is never the surface: it holds the cover and lands it on Try
 * again.
 *
 * What this does NOT do yet, by design of the parity work's order: the connection row,
 * notices and banners, the progress bar, render-ready, the reconnect on resume and the
 * rest of the hosted page's scripts arrive with the step that hosts the gateway page in
 * full. This is what sign-in needs and no more.
 */
@SuppressLint("SetJavaScriptEnabled")
class GatewaySession(
    private val activity: Activity,
    private val gatewayUrl: String,
    private val config: GatewayConfig,
    private val identityScript: String,
    private val scheduler: Scheduler = MainScheduler(),
) {
    companion object {
        private const val LOG = "ChelaGateway"
    }

    private val assets = activity.assets
    val pairing = Pairing.bundled(assets)
    private val gate = LoginGateConnect.bundled(assets)
    private val auth = NativeControlAuth.bundled(assets)
    private val device = DeviceIdentity.bundled(assets)
    private val deviceStore = DeviceIdentityStore(SecureStore(activity))
    private val probe = GatewayProbe(GatewayIdentity.bundled(assets))
    private val executor = Executors.newSingleThreadExecutor()
    private val origin: String? = originOf(gatewayUrl)

    val gatewayView: WebView = WebView(activity)
    val cover = LoadingCover(activity, gatewayUrl, gatewayUrl) { connect() }
    val pairingScreen = PairingScreen(activity, pairing)
    val state = PairingState(pairing, scheduler, onChange = { render() }, onRetry = { reload() })
    private val gateCover = LoginGateCover(
        scheduler,
        gate.deadlineMs,
        gate.gateMs,
        cover = { cover.connecting() },
        lift = { liftIfSignedIn() },
        fail = { why, title -> fail("login gate: " + why + (if (title.isEmpty()) "" else ", " + title)) },
    )

    val root = FrameLayout(activity).apply {
        addView(gatewayView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(cover.view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(pairingScreen.view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private var perLoad: List<ScriptHandler> = emptyList()
    private var settle: Scheduler.Pending? = null
    private var deadline: Scheduler.Pending? = null
    private var loaded = false
    private var closed = false
    private var renderGone = false
    private var wasPairing = false

    /** The last verdict or failure, for a test or a log to read. */
    @Volatile var lastFailure: String? = null
        private set

    init {
        gatewayView.settings.javaScriptEnabled = true
        gatewayView.settings.domStorageEnabled = true
        gatewayView.settings.mediaPlaybackRequiresUserGesture = false
        gatewayView.webViewClient = Client()
        installDoor()
        installScripts()
    }

    /** Start, or start again from Try again: probe the address, then load it. */
    fun connect() {
        if (closed) return
        // A web view whose renderer is gone cannot load again, so Try again starts the screen over.
        if (renderGone) {
            activity.recreate()
            return
        }
        cover.connecting()
        gateCover.cancel()
        state.connecting()
        lastFailure = null
        executor.execute {
            val verdict = probe.run(gatewayUrl)
            activity.runOnUiThread {
                if (closed) return@runOnUiThread
                if (!verdict.ok) {
                    Log.w(LOG, verdict.message)
                    state.failed()
                    fail(verdict.message)
                } else {
                    load()
                }
            }
        }
    }

    fun close() {
        closed = true
        state.stop()
        settle?.cancel()
        deadline?.cancel()
        gateCover.cancel()
        executor.shutdownNow()
        gatewayView.destroy()
        cover.view.destroy()
    }

    private fun load() {
        installPerLoad()
        armDeadline()
        if (!loaded) {
            loaded = true
            gatewayView.loadUrl(loadUrl())
        } else {
            gatewayView.reload()
        }
    }

    /** A pairing beat: the page's own connect again, under the pairing screen, with the handoff reinstalled. */
    private fun reload() {
        if (closed || renderGone) return
        state.connecting()
        installPerLoad()
        gatewayView.reload()
    }

    /** The gateway's own address; only a debug run seeded with a setup code carries it on the fragment. */
    private fun loadUrl(): String = config.bootstrapToken?.let { GatewayUrl.withBootstrapHandoff(gatewayUrl, it) } ?: gatewayUrl

    private fun fail(why: String) {
        lastFailure = why
        settle?.cancel()
        deadline?.cancel()
        if (!state.isPairing) cover.fail()
    }

    /** Lift once the session is signed in and the page is not sitting on its own gate. */
    private fun liftIfSignedIn() {
        if (state.phase == Pairing.Phase.AUTHENTICATED && !gateCover.onGate && !gateCover.active) {
            deadline?.cancel()
            cover.lift()
        }
    }

    /** A load nobody answers lands on Try again, the same bound the login gate's press has, so the cover can always let go. */
    private fun armDeadline() {
        deadline?.cancel()
        deadline = scheduler.schedule(gate.deadlineMs) {
            deadline = null
            if (cover.isUp && !state.isPairing && !cover.failed) fail("no answer from the page within the deadline")
        }
    }

    private fun render() {
        pairingScreen.render(state)
        if (state.isPairing) deadline?.cancel()
        // The approval landing: an open that survived the state's own settle window took
        // the pairing screen down, so the session is signed in. A first open is lifted by
        // [opened] after the same window instead, never here at once.
        if (wasPairing && state.phase == Pairing.Phase.AUTHENTICATED) liftIfSignedIn()
        wasPairing = state.isPairing
    }

    // MARK: what the page says

    private fun report(json: String) {
        val message = try { JSONObject(json) } catch (e: Exception) { return }
        val name = message.optString("name")
        when (name) {
            device.messageName -> {
                val identity = message.opt("body") as? String ?: return
                deviceStore.write(identity)
            }
            pairing.messageName -> {
                val body = message.optJSONObject("body") ?: return
                val kind = body.optString("kind")
                when (kind) {
                    pairing.name(Pairing.Phase.AUTHENTICATED) -> opened()
                    pairing.name(Pairing.Phase.PAIRING_REQUIRED) -> {
                        settle?.cancel()
                        gateCover.cancel()
                        val reason = if (body.isNull("reason")) null else body.optString("reason")
                        val requestId = if (body.isNull("requestId")) null else body.optString("requestId")
                        state.closed(pairing.refusalFromReport(reason, requestId))
                    }
                    pairing.socketClosed -> Unit
                    else -> gateCover.report(gate.read(kind, if (body.isNull("title")) null else body.optString("title")))
                }
            }
        }
    }

    /** The session socket opened: under the pairing screen the state's own window decides; otherwise the cover waits out the same window. */
    private fun opened() {
        val wasPairing = state.isPairing
        state.opened()
        if (wasPairing) return
        settle?.cancel()
        settle = scheduler.schedule(pairing.confirmMillis) {
            settle = null
            liftIfSignedIn()
        }
    }

    // MARK: installation

    private fun installDoor() {
        val rules = setOf(origin ?: return)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(gatewayView, GatewayTransport.DOOR, rules) { _, message, _, isMainFrame, _ ->
                if (isMainFrame) message.data?.let { report(it) }
            }
        } else {
            gatewayView.addJavascriptInterface(Door(), GatewayTransport.DOOR)
        }
    }

    private inner class Door {
        @JavascriptInterface
        fun postMessage(json: String) {
            activity.runOnUiThread { if (!closed) report(json) }
        }
    }

    /** The scripts every load carries, in the order they must run, the transport first. */
    private fun persistent(): List<String> = listOfNotNull(
        GatewayTransport.prelude(listOf(pairing.messageName, device.messageName)),
        identityScript.ifEmpty { null },
        device.captureScript,
        pairing.observerScript,
        gate.script,
    )

    /** The scripts rebuilt for every load: the token, read fresh from the Keystore, and the persisted identity. */
    private fun perLoadScripts(): List<String> = listOf(
        auth.installation(config.token()),
        device.seedInstallation(deviceStore.read()),
    )

    private fun installScripts() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val rules = setOf(origin ?: return)
        for (script in persistent()) WebViewCompat.addDocumentStartJavaScript(gatewayView, script, rules)
    }

    private fun installPerLoad() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val rules = setOf(origin ?: return)
        perLoad.forEach { it.remove() }
        perLoad = perLoadScripts().map { WebViewCompat.addDocumentStartJavaScript(gatewayView, it, rules) }
    }

    private fun originOf(raw: String): String? = try {
        val uri = URI(raw)
        val scheme = uri.scheme?.lowercase()
        val host = uri.host
        if ((scheme != "http" && scheme != "https") || host.isNullOrEmpty()) null
        else scheme + "://" + host + (if (uri.port >= 0) ":" + uri.port else "")
    } catch (e: Exception) {
        null
    }

    private inner class Client : WebViewClient() {
        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            // The weaker path, for a web view with no document-start scripts: the same
            // scripts, as early as this delegate can run them.
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                for (script in persistent() + perLoadScripts()) view?.evaluateJavascript(script, null)
            }
        }

        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
            val target = request?.url ?: return false
            if (originOf(target.toString()) == origin) return false
            try {
                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target.toString())))
            } catch (e: Exception) {
                Log.w(LOG, "no app opens " + target.scheme)
            }
            return true
        }

        override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
            if (request?.isForMainFrame == true) {
                state.failed()
                fail(error?.description?.toString() ?: "the page did not load")
            }
        }

        @SuppressLint("WebViewClientOnReceivedSslError")
        override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
            handler?.cancel()
            state.failed()
            fail("the gateway's certificate is not one this device trusts")
        }

        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
            renderGone = true
            fail("the page stopped")
            return true
        }
    }
}
