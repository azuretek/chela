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
 * page's session socket has opened and stayed open for the pairing settle window AND the
 * page has painted ([CoverGate], the shared probe in core/spec/render-ready.json, with its
 * backstop), the pairing screen goes up on a pairing close and drives the reconnect cadence, and the
 * page's own login gate is never the surface: it holds the cover and lands it on Try
 * again.
 *
 * Hosting the page in full adds the rest of what the other clients install on it: the
 * app frame inset ([AppFrameInset]), the reconnect-resume shim ([ReconnectResumeShim]),
 * the outbox reconcile ([OutboxReconcile]) and the injected App settings control
 * ([AppSettingsAffordance]), whose bridge is this app's one way into Settings, and the
 * client-context hook ([PromptMetadata]), which puts this device's block on every
 * outbound chat.send while the Behaviour tab's switch is on and follows that switch on a
 * live page ([followPromptMetadata]). The
 * connection row's phase ([ConnectionState]) moves with the load and the pairing state,
 * a pairing close on a session that had signed in (a revocation) routes the reader to
 * Settings on its gateways tab as the iPhone does, the cover's bar follows the load's
 * milestones ([LoadingCover.reached]), and a reconnect the wake rule asks for makes the
 * page's own transport recheck its socket ([resumed]).
 *
 * A failed load is reported to the shell ([Hooks.connectionFailed]), which raises the
 * connection notice the banner draws, and a load that arrives clears it.
 *
 * Push (#205) rides on the same page: [PushBridge] answers the Control UI's
 * `window.openclawShell` hooks (registration and the tapped item's path), and the shared
 * presence observer (core/spec/attention.json) tells [Notifier] which session is viewed,
 * so its notification is cancelled (#212). [visibility] tells the page when the app
 * leaves the screen, so the gateway notifies this device while nobody is looking.
 *
 * Once the page has painted, the appearance it resolved is read off it ([pageScheme],
 * [Appearance]) for the surfaces this app opens over it, and About reads the gateway's
 * live identity off it each time About opens ([gatewayIdentity]).
 */
@SuppressLint("SetJavaScriptEnabled")
class GatewaySession(
    private val activity: Activity,
    val gateway: Gateway,
    private val store: GatewayStore,
    private val identityScript: String,
    private val connection: ConnectionState,
    private val hooks: Hooks,
    product: String,
    private val scheduler: Scheduler = MainScheduler(),
) {
    companion object {
        private const val LOG = "NucleoGateway"
    }

    /** What the page asks of the shell around it. */
    interface Hooks {
        /** The page's own App settings control was pressed. */
        fun openAppSettings()

        /** A pairing close sent the reader somewhere: Settings, on [tab], for a revoked session. */
        fun route(route: String, tab: String)

        /** The page's session socket opened and stayed open: the page is the surface, signed in. */
        fun signedIn()

        /** The page could not be reached or loaded; [failure] is what the platform said. */
        fun connectionFailed(failure: Connection.Failure)

        /** The page's document loaded, so whatever a failure said is no longer true. */
        fun connectionRecovered()

        /** The page reported its own background, which the strips around it are painted with ([StripColour]). */
        fun pageBackground(colour: Int)

        /** The page at [origin] posted the gateway's word on this build ([ClientSupport]), each time its Control UI publishes it. */
        fun clientSupport(origin: String, body: JSONObject?)
    }

    private val gatewayUrl: String = gateway.url

    private val assets = activity.assets
    val pairing = Pairing.bundled(assets)
    private val gate = LoginGateConnect.bundled(assets)
    private val auth = NativeControlAuth.bundled(assets)
    private val device = DeviceIdentity.bundled(assets)
    private val deviceStore = DeviceIdentityStore(SecureStore(activity))
    private val probe = GatewayProbe(GatewayIdentity.bundled(assets))
    val frameInset = AppFrameInset.bundled(assets)
    val shim = ReconnectResumeShim.bundled(assets)
    val outbox = OutboxReconcile.bundled(assets)
    val affordance = AppSettingsAffordance.bundled(assets, product)
    val attention = Attention.Spec.bundled(assets)
    val withdrawals = Withdrawals.Spec.bundled(assets)
    val clientSupport = ClientSupport.Spec.bundled(assets)
    private val renderReady = RenderReady.bundled(assets)
    private val gatewayRead = ClientIdentity.gatewayRead(assets)
    val promptMetadata = PromptMetadata.bundled(assets)

    /** This device's block, built once from its own facts, never read back off a stored message. */
    val promptBlock: String = promptMetadata.formatBlock(
        promptMetadata.collect(activity, product + " (" + Naming.client(assets).ifEmpty { "nucleo-android" } + ")", versionName()),
    )
    private var promptEnabled: Boolean = store.config.promptMetadata
    private var promptScript: ScriptHandler? = null
    private val executor = Executors.newSingleThreadExecutor()
    private val origin: String? = originOf(gatewayUrl)

    /** When the page's own selection toolbar is up, so the web view's floating one is held back ([SelectionMenu]). */
    private val selectionMenu = SelectionMenu.bundled(assets)

    val gatewayView: GatewayWebView = GatewayWebView(activity)

    /**
     * What the Gateway withdrew while a push to cancel it was dropped (core/spec/attention.json,
     * withdrawals): asked through the page on resume, on a page load, when the page's socket
     * connects or the page becomes visible, and when a push arrives; the answer cancels
     * those notifications here ([Withdrawals]).
     */
    private val catchUp = CatchUp(
        withdrawals,
        PrefsCursorStore(activity),
        delivered = { Notifier.withdrawable(activity) },
        remove = { Notifier.withdraw(activity, it) },
        ask = { at, cursor, who -> if (!closed && !renderGone && at == origin) gatewayView.evaluateJavascript(withdrawals.statement(cursor, who), null) },
    )
    private val push = PushBridge(
        activity,
        SecureStore(activity),
        PushStatus.origin(gatewayUrl),
        attention.acceptsClear,
        ClientIdentity.registrationClient(product, Naming.client(assets).ifEmpty { "nucleo-android" }, versionName()),
    ) { if (closed) null else gatewayView }
    val cover = LoadingCover(activity, gateway.label, gatewayUrl) { connect() }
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
    private var settling = false

    /**
     * The cover is held until the loaded page has painted: the shared probe, evaluated on
     * the page, answers over the transport ([RenderReady.MESSAGE_NAME]), or the backstop
     * lets go. A load of ours holds it again.
     */
    val paint = CoverGate(
        scheduler,
        renderReady.backstopMs,
        probe = { generation ->
            val statement = renderReady.installation(generation)
            if (statement != null) gatewayView.evaluateJavascript(statement, null)
            statement != null
        },
        lift = { why ->
            if (why != "rendered") Log.i(LOG, "the page reported no paint (" + why + "); the cover may lift anyway")
            readScheme()
            liftIfSignedIn()
        },
    )

    /** The appearance the page resolved for its palette (core/appearance.js), read once it painted. */
    @Volatile var pageScheme: String = Appearance.SYSTEM
        private set
    private var deadline: Scheduler.Pending? = null
    private var loaded = false
    private var closed = false
    private var renderGone = false
    private var wasPairing = false
    private var routed = false
    private var loadFailed = false
    private var frame: Pair<Double, Double> = 0.0 to 0.0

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
        WithdrawalsTrigger.hold(this)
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
        paint.hold()
        gateCover.cancel()
        state.connecting()
        connection.connecting(gateway.id)
        lastFailure = null
        executor.execute {
            val verdict = probe.run(gatewayUrl)
            activity.runOnUiThread {
                if (closed) return@runOnUiThread
                if (!verdict.ok) {
                    Log.w(LOG, verdict.message)
                    state.failed()
                    fail(verdict.message)
                    hooks.connectionFailed(Connection.Failure(null, verdict.message))
                } else {
                    load()
                }
            }
        }
    }

    fun close() {
        closed = true
        WithdrawalsTrigger.release(this)
        state.stop()
        paint.hold()
        cancelSettle()
        deadline?.cancel()
        gateCover.cancel()
        executor.shutdownNow()
        push.close()
        gatewayView.destroy()
        cover.lift()
        cover.view.destroy()
    }

    private fun load() {
        installPerLoad()
        armDeadline()
        // A pairing code waiting for this gateway needs a load of its own, because its token
        // rides that load's fragment and a reload carries none.
        if (!loaded || store.hasPairingToken(gateway.id)) {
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
        connection.connecting(gateway.id)
        paint.hold()
        installPerLoad()
        gatewayView.reload()
    }

    /**
     * The gateway's own address, with a pairing code's bootstrap token on the fragment for the
     * one load that takes it (core/spec/pairing-code.json), or a debug run's seeded setup code.
     */
    private fun loadUrl(): String =
        (store.takePairingToken(gateway.id) ?: store.bootstrapToken)?.let { GatewayUrl.withBootstrapHandoff(gatewayUrl, it) } ?: gatewayUrl

    private fun fail(why: String) {
        lastFailure = why
        if (!state.isPairing) connection.failed(gateway.id)
        cancelSettle()
        deadline?.cancel()
        if (!state.isPairing) cover.fail()
    }

    private fun cancelSettle() {
        settle?.cancel()
        settle = null
        settling = false
    }

    /**
     * Lift once the session is signed in, its open has outlived the settle window, the page
     * has painted, and it is not sitting on its own gate.
     */
    private fun liftIfSignedIn() {
        if (state.phase == Pairing.Phase.AUTHENTICATED && !settling && paint.rendered && !gateCover.onGate && !gateCover.active) {
            deadline?.cancel()
            val wasUp = cover.isUp
            cover.lift()
            if (wasUp) hooks.signedIn()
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
        // The row follows the pairing contract: pending while the gateway holds the
        // session, and connected only once an open survived the settle window.
        if (state.isPairing && !wasPairing) connection.pending(gateway.id)
        if (wasPairing && state.phase == Pairing.Phase.AUTHENTICATED) {
            connection.confirm()
            hooks.signedIn()
        }
        wasPairing = state.isPairing
        // A revocation (a pairing close on a session that had signed in) goes to Settings,
        // on its gateways tab, once per stay in pairing-required.
        val route = state.route
        if (route == null) routed = false
        if (route == pairing.routeSettingsGateways && !routed) {
            routed = true
            hooks.route(route, pairing.routeSettingsTab)
        }
    }

    /**
     * Back at the front: ask the page's own transport to recheck its socket, without
     * replacing the document. The Control UI coalesces this with visibility and checks the
     * socket's health, so a healthy connection is left alone; the iPhone's
     * GatewayPage.resumeConnection sends the same signal.
     */
    fun resumed(done: () -> Unit = {}) {
        if (closed || renderGone || !loaded) return done()
        gatewayView.evaluateJavascript("window.dispatchEvent(new Event('online'))") { done() }
    }

    /**
     * Tell the page whether the app is on screen (`openclaw:shell-visibility`), so it
     * reports itself hidden as the app leaves and the gateway notifies this device.
     */
    fun visibility(visible: Boolean) {
        if (closed || renderGone || !loaded) return
        gatewayView.evaluateJavascript(ShellVisibility.script(visible), null)
    }

    /**
     * Ask the page what the Gateway withdrew since the stored cursor ([CatchUp]). The
     * script waits for the page's socket to connect, so this is safe before it has.
     */
    fun catchUpWithdrawals() {
        if (closed || renderGone) return
        catchUp.begin(origin)
    }

    /** A tapped notification's item: the page takes the path and opens it. */
    fun openAttention(path: String?) {
        PushBridge.open(path, if (closed) null else gatewayView)
    }

    /** Read the appearance the page resolved for its palette, for the surfaces opened over it. */
    private fun readScheme() {
        if (closed || renderGone || !loaded) return
        gatewayView.evaluateJavascript(Appearance.pageModeRead) { answer -> pageScheme = Appearance.schemeFromRead(answer) }
    }

    /**
     * The gateway's live identity, read off this page with the shared read; null for every
     * non-answer (no page yet, a page that throws, a gateway that published none), and
     * About then draws no gateway row rather than a remembered one.
     */
    fun gatewayIdentity(done: (JSONObject?) -> Unit) {
        if (closed || renderGone || !loaded || gatewayRead.isEmpty()) return done(null)
        gatewayView.evaluateJavascript(gatewayRead) { answer -> done(ClientIdentity.parseGateway(ClientIdentity.evaluated(answer))) }
    }

    /**
     * The Behaviour tab's switch moved: hand the hook its new configuration on the live
     * page, and replace the document-start installation so the next load carries it too.
     * The hook re-reads its configuration on every send, so nothing is stacked or reloaded.
     */
    fun followPromptMetadata() {
        val enabled = store.config.promptMetadata
        if (closed || enabled == promptEnabled) return
        promptEnabled = enabled
        installPromptMetadata()
        if (loaded && !renderGone) gatewayView.evaluateJavascript(promptMetadata.configuration(enabled, promptBlock), null)
    }

    /** Move the frame the app's chrome takes off the page, through the setter the shared script left. */
    fun setFrame(top: Double, bottom: Double) {
        if (frame == top to bottom) return
        frame = top to bottom
        if (loaded) gatewayView.evaluateJavascript(frameInset.setStatement(top, bottom), null)
    }

    /**
     * Ask the Control UI to open its own settings and tell [done] once that page has
     * painted, bounded by the spec's deadline, so the Settings surface over it is taken
     * away onto the destination rather than onto the page it was leaving. [done] runs on
     * every path.
     */
    fun openControlUiSettings(done: () -> Unit) {
        if (closed || !loaded) return done()
        gatewayView.evaluateJavascript(affordance.controlUiSettingsSource()) { pressed ->
            val ready = affordance.controlUiSettingsReadySource()
            if (pressed != "true" || ready == null) {
                if (pressed != "true") Log.w(LOG, "the Control UI has no settings control to press")
                done()
                return@evaluateJavascript
            }
            val until = android.os.SystemClock.uptimeMillis() + affordance.readyTimeoutMs
            fun ask() {
                if (closed) return done()
                gatewayView.evaluateJavascript(ready) { answer ->
                    when {
                        answer == "true" -> done()
                        android.os.SystemClock.uptimeMillis() >= until -> {
                            Log.w(LOG, "the Control UI did not paint its settings within the deadline")
                            done()
                        }
                        else -> scheduler.schedule(affordance.pollMs) { ask() }
                    }
                }
            }
            ask()
        }
    }

    // MARK: what the page says

    private fun report(json: String) {
        val message = try { JSONObject(json) } catch (e: Exception) { return }
        val name = message.optString("name")
        when (name) {
            AppSettingsAffordance.MESSAGE_NAME -> hooks.openAppSettings()
            selectionMenu.messageName -> gatewayView.selectionReport = SelectionMenu.Report.from(message.opt("body"))
            StripColour.MESSAGE_NAME -> StripColour.parse(message.opt("body"))?.let { hooks.pageBackground(it) }
            PushBridge.MESSAGE_NAME -> message.optJSONObject("body")?.let { push.receive(it) }
            attention.messageName -> Notifier.clear(activity, Attention.Report.from(message.optJSONObject("body")))
            withdrawals.messageName -> catchUp.receive(origin, message.optJSONObject("body"))
            clientSupport.messageName -> origin?.let { hooks.clientSupport(it, message.optJSONObject("body")) }
            RenderReady.MESSAGE_NAME -> {
                val body = message.optJSONObject("body") ?: return
                paint.painted(body.optInt("generation", -1), body.optString("how", "rendered"))
            }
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
                        cancelSettle()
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
        cancelSettle()
        settling = true
        settle = scheduler.schedule(pairing.confirmMillis) {
            settle = null
            settling = false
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
        GatewayTransport.prelude(listOf(pairing.messageName, device.messageName, PushBridge.MESSAGE_NAME, attention.messageName, withdrawals.messageName, clientSupport.messageName, RenderReady.MESSAGE_NAME, StripColour.MESSAGE_NAME, selectionMenu.messageName, AppSettingsAffordance.MESSAGE_NAME)),
        frameInset.installation(0.0, 0.0),
        identityScript.ifEmpty { null },
        device.captureScript,
        pairing.observerScript,
        gate.script,
        shim.script,
        outbox.script,
        affordance.installation(),
        PushBridge.script,
        attention.observerScript,
        withdrawals.script,
        clientSupport.script,
        StripColour.script,
        selectionMenu.script,
    )

    /** The scripts rebuilt for every load: the token, read fresh from the Keystore, and the persisted identity. */
    private fun perLoadScripts(): List<String> = listOf(
        auth.installation(store.token(gateway.id)),
        device.seedInstallation(deviceStore.read()),
    )

    /** The client-context hook with this client's values, the iPhone's PromptMetadata.installation. */
    private fun promptInstallation(): String = promptMetadata.installation(promptEnabled, promptBlock)

    private fun installScripts() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val rules = setOf(origin ?: return)
        for (script in persistent()) WebViewCompat.addDocumentStartJavaScript(gatewayView, script, rules)
        installPromptMetadata()
    }

    /** At document start, because the hook replaces WebSocket.prototype.send before the page opens a socket. */
    private fun installPromptMetadata() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val rules = setOf(origin ?: return)
        promptScript?.remove()
        promptScript = WebViewCompat.addDocumentStartJavaScript(gatewayView, promptInstallation(), rules)
    }

    private fun installPerLoad() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val rules = setOf(origin ?: return)
        perLoad.forEach { it.remove() }
        perLoad = perLoadScripts().map { WebViewCompat.addDocumentStartJavaScript(gatewayView, it, rules) }
    }

    private fun versionName(): String = try {
        activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: ""
    } catch (e: Exception) {
        ""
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
            loadFailed = false
            cover.reached("navigated")
            // The weaker path, for a web view with no document-start scripts: the same
            // scripts, as early as this delegate can run them.
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                for (script in persistent() + promptInstallation() + perLoadScripts()) view?.evaluateJavascript(script, null)
            }
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            // The page's document loaded, which is not the session opening: an unapproved
            // device is served this page too, so the reducer holds pending through it.
            if (!loadFailed && originOf(url ?: "") == origin) {
                cover.reached("dom")
                // The load finishing is not the page on screen: the cover waits for its paint.
                paint.loaded()
                connection.connected(gateway.id)
                hooks.connectionRecovered()
                // A fresh document: catch up once its socket connects (the script waits for it).
                catchUpWithdrawals()
                if (frame != 0.0 to 0.0) view?.evaluateJavascript(frameInset.setStatement(frame.first, frame.second), null)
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
                loadFailed = true
                state.failed()
                val description = error?.description?.toString()
                fail(description ?: "the page did not load")
                hooks.connectionFailed(Connection.Failure(Connection.netCode(description), description))
            }
        }

        @SuppressLint("WebViewClientOnReceivedSslError")
        override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
            handler?.cancel()
            loadFailed = true
            state.failed()
            fail("the gateway's certificate is not one this device trusts")
            hooks.connectionFailed(Connection.Failure(null, "The gateway's certificate is not one this device trusts."))
        }

        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
            // The desktop's rendererGone: the page's process died under it.
            IssueReporter.live?.report("rendererGone")
            renderGone = true
            fail("the page stopped")
            hooks.connectionFailed(Connection.Failure(null, "The page stopped responding. Try connecting again."))
            return true
        }
    }
}
