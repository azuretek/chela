package com.azuretek.claw.android

import android.app.Activity
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowInsets
import android.widget.FrameLayout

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

    private lateinit var root: FrameLayout
    private lateinit var about: AboutHost
    private lateinit var connection: Connection
    private var identityScript: String = ""
    private var product: String = "Chela"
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Read from the bundled spec rather than declared here, so the product name has one owner.
        product = Naming.product(assets).ifEmpty { "Chela" }
        // The same identity script the desktop and iOS install (core/spec/client-identity.json),
        // so a Control UI hosted here names this client first, the same way on every client.
        identityScript = ClientIdentity.installation(assets, product, Naming.client(assets).ifEmpty { "chela-android" }, versionName())
        connection = Connection.bundled(assets)

        // About's host, and the updater that reports to it.
        about = AboutHost(this, versionName(), notify = {
            aboutSurface?.evaluate("window.__chelaAboutChanged && window.__chelaAboutChanged()")
        }, onClose = { closeAbout() })
        updater = ApkUpdater(this, versionName(), about::report).also {
            ApkUpdater.live = it
            about.updater = it
        }

        store = GatewayStore(this).also { it.seedFromLaunch(intent) }
        connectionState = ConnectionState(connection) { settings?.host?.emit("state") }
        store.onChange = {
            settings?.host?.emit("state")
            // The page follows the list: the active gateway removed, its address edited or
            // its credential cleared changes what can be shown. Switching gateways is still
            // a Connect, because only a Connect moves the active pointer.
            val wanted = store.activeGateway?.takeIf { store.holdsCredential(it) }
            if (session != null && wanted != session?.gateway) show()
        }

        // The wake rule decides when the page's transport is asked to recheck its socket;
        // this only reports what happened, by the names the spec gives this client.
        wake = WakeMonitor(WakeRule.bundled(assets)) { android.util.Log.i("ChelaWake", it) }.also { monitor ->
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
        show()

        // A release build looks for a newer release once at launch and offers it if
        // there is one; a debug build only checks when asked, so a test run or the boot
        // proof never meets an offer it did not ask for.
        if (!BuildConfig.DEBUG) updater?.check(asked = false)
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
        }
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
            android.util.Log.w("ChelaWake", "the network cannot be watched: " + e.message)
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
        )
        settings = SettingsSurface(this, host, asPage, tab).also {
            root.addView(it.view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        aboutSurface?.view?.bringToFront()
    }

    /** Take Settings away, which only happens when there is a gateway page behind it to reveal. */
    fun closeSettings() {
        if (session == null) return
        closeAbout()
        settings?.let { root.removeView(it.view); it.destroy() }
        settings = null
    }

    private inner class SettingsActions : SettingsHost.Actions {
        override fun close() = closeSettings()

        override fun connect() = show()

        override fun openAbout() {
            if (aboutSurface != null) return
            aboutSurface = AboutSurface(this@MainActivity, about, identityScript).also {
                root.addView(it.view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            }
        }

        override fun openControlUiSettings() {
            val page = session ?: return closeSettings()
            page.openControlUiSettings { closeSettings() }
        }
    }

    private fun closeAbout() {
        aboutSurface?.let { root.removeView(it.view); it.destroy() }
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
        wake.report("lifecycle:start")
    }

    override fun onStop() {
        wake.report("lifecycle:stop")
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        // Back from Android's "install unknown apps" setting: an update waiting on it continues.
        updater?.resumed()
    }

    override fun onDestroy() {
        if (ApkUpdater.live === updater) ApkUpdater.live = null
        network?.let { cb -> (getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.unregisterNetworkCallback(cb) }
        session?.close()
        settings?.destroy()
        aboutSurface?.destroy()
        super.onDestroy()
    }

    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "0"
    } catch (e: Exception) {
        "0"
    }
}
