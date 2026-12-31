package com.azuretek.claw.android

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowInsets
import android.widget.FrameLayout
import org.json.JSONObject

/**
 * The app's one screen, and what decides which surface it shows.
 *
 * The shell supplies web views, secure storage and the hosts the shared pages talk to,
 * and nothing else: every screen and rule is in core/, which the build copies into the
 * APK's assets. The decision is the iPhone's ContentView's:
 *
 * - **An active gateway that holds a credential is the screen**: [GatewaySession], the
 *   Control UI under the shared loading cover, with the pairing screen over both while
 *   the device waits for approval.
 * - **Otherwise Settings is the screen**: the shared Settings page, as the whole window
 *   when no gateway is configured at all, which is where a release build is pointed at
 *   a gateway and given its token.
 * - **Settings opens over the gateway page** from the page's own App settings control
 *   (the injected affordance, this app's one way in), and on a revoked session, on the
 *   gateways tab. About opens over Settings from its own About link.
 *
 * A Connect in Settings makes that gateway active and this follows it: the same gateway
 * reconnects, another one replaces the page.
 */
class MainActivity : Activity() {

    companion object {
        /** The ids the shell raises notices under, the same ids the other clients use. */
        const val NOTICE_CONNECTION = "connection"
        const val NOTICE_BOOTSTRAP = "bootstrap"
    }

    private lateinit var root: FrameLayout

    /** About's host; its live gateway read is read by the instrumented tests. */
    lateinit var about: AboutHost
        private set
    private lateinit var connection: Connection
    private var identityScript: String = ""
    private var product: String = "Núcleo"
    private var updater: ApkUpdater? = null
    private var network: ConnectivityManager.NetworkCallback? = null

    /** The wake and reconnect rule's live state (core/spec/wake.json); read by the instrumented tests. */
    lateinit var wake: WakeMonitor
        private set

    /** The gateway list and its credentials; read by the instrumented tests. */
    lateinit var store: GatewayStore
        private set

    /** The connection row's phase, which the session moves and Settings draws. */
    lateinit var connectionState: ConnectionState
        private set

    /** The gateway page, when one is the screen; null while Settings is the app. */
    var session: GatewaySession? = null
        private set

    /** Settings, while it is on screen. */
    var settings: SettingsSurface? = null
        private set

    /** About, while it is on screen. */
    var aboutSurface: AboutSurface? = null
        private set

    /** The conditions on the bar (core/notices.js's store), and the bar that draws them. */
    lateinit var notices: NoticeStore
        private set
    lateinit var noticeLayer: NoticeLayer
        private set

    /** The launcher icon and its choice (core/spec/app-icons.json); read by the instrumented tests. */
    lateinit var appIcons: AppIconHost
        private set

    /** The boot-attempt marker, for the crash-loop check (core/spec/bootstrap-health.json). */
    lateinit var bootMarker: BootMarker
        private set
    private var booted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Read from the bundled spec rather than declared here, so the product name has one owner.
        product = Naming.product(assets).ifEmpty { "Núcleo" }
        // The reporter before anything else that can fail, so a crash from here on is caught
        // as a report and what earlier runs queued is sent (core/spec/issue-report.json).
        IssueReporter.start(this, intent, versionName(), product)
        // The same identity script the desktop and iOS install (core/spec/client-identity.json),
        // so a Control UI hosted here names this client first, the same way on every client.
        identityScript = ClientIdentity.installation(assets, product, Naming.client(assets).ifEmpty { "nucleo-android" }, versionName())
        connection = Connection.bundled(assets)
        notices = NoticeStore.bundled(assets)
        checkBoot()

        // What this build may do about a new version: the shared policy's answer for
        // Android (core/updates.js). A release build checks at launch; a debug build is
        // the source run, and checks only when asked.
        val updatePlan = UpdatePolicy.bundled(assets).forThisBuild(release = !BuildConfig.DEBUG)

        // About's host, and the updater that reports to it.
        about = AboutHost(this, versionName(), notify = {
            aboutSurface?.evaluate("window.__chelaAboutChanged && window.__chelaAboutChanged()")
        }, onClose = { closeAbout() }, plan = updatePlan)
        updater = ApkUpdater(this, versionName(), about::report).also {
            ApkUpdater.live = it
            about.updater = it
        }

        store = GatewayStore(this).also { it.seedFromLaunch(intent) }
        appIcons = AppIconHost(this, AppIcons.bundled(assets))
        connectionState = ConnectionState(connection) { settings?.host?.emit("state") }
        store.onChange = {
            settings?.host?.emit("state")
            // The Behaviour tab's switch reaches the live page at once, not at the next load.
            session?.followPromptMetadata()
            // The page follows the list: the active gateway removed, its address edited or
            // its credential cleared changes what can be shown. Switching gateways is still
            // a Connect, because only a Connect moves the active pointer.
            val wanted = store.activeGateway?.takeIf { store.holdsCredential(it) }
            if (session != null && wanted != session?.gateway) show()
        }

        // The wake rule decides when the page's transport is asked to recheck its socket;
        // this only reports what happened, by the names the spec gives this client.
        wake = WakeMonitor(WakeRule.bundled(assets)) { android.util.Log.i("NucleoWake", it) }.also { monitor ->
            monitor.reconnect = { session?.resumed { monitor.report("page:rendered") } }
        }
        watchNetwork()

        root = FrameLayout(this)
        // The page is laid out inside the system bars and the keyboard, so the frame the
        // page publishes (AppFrameInset) is the chrome drawn over it, as on the desktop.
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = systemInsets(insets)
            view.setPadding(bars[0], bars[1], bars[2], bars[3])
            insets
        }
        setContentView(root)
        bootMarker.read()?.let { marker -> bootHealth.reachedStage(marker, "window-create")?.let { bootMarker.write(it) } }
        noticeLayer = NoticeLayer(this, notices, BannerSpec.bundled(assets)) { command -> noticeAction(command) }
        notices.onChange = {
            noticeLayer.changed()
            settings?.host?.emit("notices")
        }
        show()
        noticeLayer.attach(root)
        noticeLayer.changed()

        // Push (#205): the channels Android Settings lists, a row that re-reads when the
        // push path learns something, and a tap that launched the app opens its item.
        Notifier.channels(this)
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        Push.changed = { main.post { settings?.host?.emit("state") } }
        openAttention(intent)

        // A release build looks for a newer release once at launch and offers it if
        // there is one; a debug build only checks when asked, so a test run or the boot
        // proof never meets an offer it did not ask for.
        if (updatePlan.check) updater?.check(asked = false)
    }

    @Suppress("DEPRECATION")
    private fun systemInsets(insets: WindowInsets): IntArray =
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout())
            intArrayOf(i.left, i.top, i.right, i.bottom)
        } else {
            intArrayOf(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
        }

    /** The surface for the configuration as it stands: the active gateway's page, or Settings as the app. */
    private fun show() {
        val gateway = store.activeGateway?.takeIf { store.holdsCredential(it) }
        if (gateway == null) {
            session?.let { root.removeView(it.root); it.close() }
            session = null
            openSettings(tab = null)
            return
        }
        val current = session
        if (current != null && current.gateway == gateway) {
            current.connect()
        } else {
            current?.let { root.removeView(it.root); it.close() }
            // A prompt is about the gateway that raised it: another gateway says its own.
            forgetClientSupport()
            session = GatewaySession(this, gateway, store, identityScript, connectionState, Hooks(), product).also {
                root.addView(it.root, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                it.connect()
            }
        }
        closeSettings()
    }

    private inner class Hooks : GatewaySession.Hooks {
        override fun openAppSettings() = openSettings(tab = null)

        override fun route(route: String, tab: String) = openSettings(tab = tab)

        override fun signedIn() {
            wake.report("page:rendered")
            readTheme {}
        }

        override fun pageBackground(colour: Int) = paintStrips(colour)

        override fun clientSupport(origin: String, body: JSONObject?) = applyClientSupport(origin, body)

        override fun connectionFailed(failure: Connection.Failure) {
            val label = session?.gateway?.label
            val notice = connection.failureNotice(label, failure)
            notices.set(NOTICE_CONNECTION, notice.message, tone = notice.tone, detail = notice.detail, action = notice.action)
        }

        override fun connectionRecovered() {
            notices.clear(NOTICE_CONNECTION)
            booted()
        }
    }

    /** The update prompt's words and rule (core/spec/client-support.json). */
    private val clientSupportSpec by lazy { ClientSupport.Spec.bundled(assets) }

    /** The update prompt on screen: the link its button opens and the gateway origin that raised it. */
    private var clientSupportShown: Pair<String, String>? = null

    /**
     * The gateway page's word on this build: raise the update prompt when this build is
     * older than the gateway supports, and take it down otherwise, so a gateway that sends
     * no entry clears one an earlier gateway raised.
     */
    private fun applyClientSupport(origin: String, body: JSONObject?) {
        val spec = clientSupportSpec
        val current = ClientIdentity.split(versionName()).version
        val prompt = ClientSupport.prompt(current, ClientSupport.read(body, spec), ClientSupport.PLATFORM, spec, product)
        if (prompt == null) {
            forgetClientSupport()
            return
        }
        clientSupportShown = prompt.url to origin
        notices.set(prompt.id, prompt.message, tone = prompt.tone, detail = prompt.detail, action = prompt.action)
    }

    private fun forgetClientSupport() {
        if (clientSupportShown == null) return
        clientSupportShown = null
        notices.clear(clientSupportSpec.noticeId)
    }

    /** What a notice's button asks for. The connection notice's is the way to Settings. */
    private fun noticeAction(command: String) {
        when (command) {
            "settings" -> openSettings(tab = null)
            // The link the gateway sent with the prompt, never one of ours.
            clientSupportSpec.command -> clientSupportShown?.let { (url, _) ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) {
                    android.util.Log.w("NucleoNotices", "no app opens the update link: ${e.message}")
                }
            }
            else -> android.util.Log.w("NucleoNotices", "no host command for a notice: $command")
        }
    }

    private lateinit var bootHealth: BootstrapHealth

    /**
     * The crash-loop check, before anything is built: a marker still there from earlier
     * launches of this build is a boot that never finished, and enough of them in a row is
     * the broken-build notice. Then this boot's own attempt is written, and it is cleared
     * once a page has loaded ([booted]).
     */
    private fun checkBoot() {
        bootHealth = BootstrapHealth.bundled(assets)
        bootMarker = BootMarker(this, bootHealth)
        val version = versionName()
        val previous = bootMarker.read()
        val verdict = bootHealth.assess(previous, version)
        bootHealth.brokenBuildBanner(verdict, canRollback = false)?.let { banner ->
            notices.set(NOTICE_BOOTSTRAP, banner.message, detail = banner.detail)
            // The loop is reported with its count and the stage it died at, as on the iPhone.
            IssueReporter.live?.report("bootFailure", mapOf("bootAttempts" to banner.attempts, "stage" to banner.stage))
            // Android installs nothing lower than what is installed, so there is no rollback to plan.
            val plan = bootHealth.rollbackPlan(version, verdict, lastKnownGood = null, canInstall = false)
            android.util.Log.w("NucleoBoot", "this build failed to start " + verdict.attempts + " times; rollback: " + (plan.skip ?: "planned"))
        }
        bootMarker.write(bootHealth.beginAttempt(previous, version, bootHealth.stages.first()))
    }

    /** A page loaded: this boot finished, so nothing is left for the next launch to count. */
    private fun booted() {
        if (booted) return
        booted = true
        bootMarker.clear()
    }

    /**
     * The default network going away and coming back, reported to the wake rule. The first
     * answer after registering is the state as it stands, not a change, so it is only noted.
     */
    private fun watchNetwork() {
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        // The callback runs on the system's own thread, and can fire while onCreate is still
        // building the screen, so every report is posted to the main looper.
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        var current: Network? = null
        var known = false
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(net: Network) {
                main.post {
                    val was = current
                    current = net
                    if (!known) { known = true; return@post }
                    wake.report(if (was == null) "ConnectivityManager:available" else if (was != net) "ConnectivityManager:network-changed" else return@post)
                }
            }

            override fun onLost(net: Network) {
                main.post {
                    if (current != net) return@post
                    current = null
                    known = true
                    wake.report("ConnectivityManager:lost")
                }
            }

            override fun onCapabilitiesChanged(net: Network, caps: NetworkCapabilities) = Unit
        }
        try {
            manager.registerDefaultNetworkCallback(callback)
            network = callback
        } catch (e: Exception) {
            android.util.Log.w("NucleoWake", "the network cannot be watched: " + e.message)
        }
    }

    /** Open Settings, on [tab] when one is named; a Settings already open on another tab is replaced. */
    fun openSettings(tab: String?) {
        val asPage = !store.hasGateway
        val open = settings
        if (open != null && open.asPage == asPage && (tab == null || open.tab == tab)) {
            open.host.emit("state")
            return
        }
        open?.let { root.removeView(it.view); it.destroy() }
        val host = SettingsHost(
            store,
            connectionState,
            GatewayProbe(GatewayIdentity.bundled(assets)),
            BundledSpec.text(assets, "spec/settings.json"),
            product,
            versionName(),
            SettingsActions(),
            appIcons,
            push = {
                val gateway = store.activeGateway
                Push.status(this, PushStatus.origin(gateway?.url), gateway?.label).payload()
            },
            pairing = PairingCode.bundled(assets),
        )
        settings = SettingsSurface(Appearance.context(this, pageScheme()), host, asPage, tab).also {
            it.onLoaded = { booted() }
            root.addView(it.view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        aboutSurface?.view?.bringToFront()
        if (::noticeLayer.isInitialized) noticeLayer.raise()
        // The icon picker previews in the mode in force, so the page is read as Settings opens.
        readTheme { changed -> if (changed) settings?.host?.emit("state") }
    }

    /**
     * Read the live accent and mode off the gateway page into [appIcons], then [done] with
     * whether they changed. No page is no answer, and leaves the last one read.
     */
    fun readTheme(done: (Boolean) -> Unit) {
        val page = session ?: return done(false)
        page.gatewayView.evaluateJavascript(AppIconHost.PROBE) { result -> done(appIcons.read(result)) }
    }

    /** Take Settings away, which only happens when there is a gateway page behind it to reveal. */
    fun closeSettings() {
        if (session == null) return
        closeAbout()
        settings?.let { depart(it) }
        settings = null
    }

    /** Take [page] off the window once its own departure has played (ui/surface.js leave()). */
    private fun depart(page: SharedPage) {
        page.leave {
            root.removeView(page.view)
            page.destroy()
        }
    }

    /**
     * The colour the strips the system bars leave are painted, the page's own background as
     * it last reported it ([StripColour]); null until a page has reported one.
     */
    @Volatile var stripColour: Int? = null
        private set

    /**
     * Paint both strips from the page's background, the seventh rule: ONE painter, the
     * root's background, which shows through the padding the system bars leave, so the top
     * and the bottom cannot disagree. The bars' own colours are set too for a device that
     * draws them itself, and their icons are made dark on a light page and light on a dark
     * one so they stay readable on it.
     */
    @Suppress("DEPRECATION")
    private fun paintStrips(colour: Int) {
        stripColour = colour
        root.setBackgroundColor(colour)
        window.statusBarColor = colour
        window.navigationBarColor = colour
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        val light = StripColour.isLight(colour)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val both = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (light) both else 0, both)
        } else {
            val flags = android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            val decor = window.decorView
            decor.systemUiVisibility = if (light) decor.systemUiVisibility or flags else decor.systemUiVisibility and flags.inv()
        }
    }

    private inner class SettingsActions : SettingsHost.Actions {
        override fun close() = closeSettings()

        override fun connect() = show()

        override fun openAbout() = this@MainActivity.openAbout()

        override fun openControlUiSettings() {
            val page = session ?: return closeSettings()
            page.openControlUiSettings { closeSettings() }
        }

        override fun openNotificationSettings() {
            try {
                startActivity(
                    Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName),
                )
            } catch (e: Exception) {
                android.util.Log.w("NucleoPush", "no settings screen for this app's notifications: " + e.message)
            }
        }
    }

    /** The appearance the gateway page resolved, which our surfaces are drawn in; the device's without a page. */
    private fun pageScheme(): String = session?.pageScheme ?: Appearance.SYSTEM

    /**
     * Open About over Settings. The gateway it names is read live off the gateway page as
     * it opens, and the page is told to draw again when the read lands; with no page
     * there is no gateway to name, and none is remembered.
     */
    fun openAbout() {
        if (aboutSurface != null) return
        about.gateway = null
        session?.gatewayIdentity { about.gatewayRead(it) }
        aboutSurface = AboutSurface(Appearance.context(this, pageScheme()), about, identityScript).also {
            root.addView(it.view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        noticeLayer.raise()
    }

    private fun closeAbout() {
        aboutSurface?.let { depart(it) }
        aboutSurface = null
    }

    @Deprecated("Activity.onBackPressed is the API for a plain Activity at this minSdk")
    override fun onBackPressed() {
        when {
            aboutSurface != null -> closeAbout()
            settings != null && session != null -> closeSettings()
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    override fun onStart() {
        super.onStart()
        // In front: an alert arriving now is the page's to show (issue 212, rules 1 to 3).
        Foreground.inFront = true
        session?.visibility(true)
        wake.report("lifecycle:start")
    }

    override fun onStop() {
        // Leaving the screen: the page says so to its gateway, which notifies this device (rule 4).
        Foreground.inFront = false
        session?.visibility(false)
        wake.report("lifecycle:stop")
        // The launcher icon is switched as the app leaves the screen, never while it is in
        // use: the alias being disabled can be the one this task was started under. A theme
        // changed while the app was open, or an icon picked in Settings, lands here. An
        // activity that is finishing may not get the probe's answer back, so it switches
        // on the last one read.
        if (!isChangingConfigurations) {
            if (isFinishing) appIcons.leaving() else readTheme { appIcons.leaving() }
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        // Back from Android's "install unknown apps" setting: an update waiting on it continues.
        updater?.resumed()
        // Back from Android's notification settings: the push row says what changed.
        settings?.host?.emit("state")
        // Back in front: cancel what the Gateway withdrew while a push to do it was dropped.
        session?.catchUpWithdrawals()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openAttention(intent)
    }

    /** A tapped notification: the gateway page comes to the front and opens the exact item. */
    private fun openAttention(intent: Intent?) {
        if (intent?.action != Notifier.ACTION_OPEN) return
        val path = intent.getStringExtra(Notifier.EXTRA_PATH) ?: return
        // Taken once, so a recreated activity does not open it again. The extra goes rather
        // than the action: the action is part of the intent's identity, which Android and the
        // test harness match the activity by.
        intent.removeExtra(Notifier.EXTRA_PATH)
        if (session != null) closeSettings()
        session?.openAttention(path) ?: PushBridge.open(path, null)
    }

    @Deprecated("Activity.onRequestPermissionsResult is the API for a plain Activity at this minSdk")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        @Suppress("DEPRECATION") super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PushBridge.PERMISSION_REQUEST) PushBridge.permissionAnswered()
    }

    override fun onDestroy() {
        if (ApkUpdater.live === updater) ApkUpdater.live = null
        network?.let { cb -> (getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.unregisterNetworkCallback(cb) }
        session?.close()
        settings?.destroy()
        aboutSurface?.destroy()
        if (::noticeLayer.isInitialized) noticeLayer.destroy()
        super.onDestroy()
    }

    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "0"
    } catch (e: Exception) {
        "0"
    }
}
