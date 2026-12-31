package com.azuretek.claw.android

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.webkit.JavascriptInterface
import org.json.JSONArray
import org.json.JSONObject

/**
 * The Android half of the contract the shared About page talks to.
 *
 * core/ui/about.html and about.js are the same files the desktop and the iPhone load,
 * and the page reads `window.clawDesktop` and no other door: `about()` for the state it
 * draws, `checkUpdates`, `openReleases` and `closeOverlay`, and one event,
 * `onAboutChanged`. The desktop builds that object over IPC and the iPhone over a
 * WKScriptMessageHandler (mobile/Nucleo/AboutHost.swift); this builds it over a
 * JavascriptInterface, installed at document start by [script] before about.js runs,
 * because about.js throws when it finds no host.
 *
 * What it says about updating is this app's own answer: [ApkUpdater] reads the releases
 * feed, offers a newer build, and verifies and installs it on yes, and every step it
 * reports lands on the status line here. Whether this build can install, and whether it
 * looks on its own, is the shared update policy's answer for Android ([UpdatePolicy]).
 *
 * The gateway rows name the gateway in front of the reader, read live off the gateway
 * page each time About opens ([gateway], the shared read in
 * core/spec/client-identity.json), never a bundled pin: this client does not ship
 * core/spec/upstream-reference.json, and AboutHostTest holds it to that.
 */
class AboutHost(
    private val context: Context,
    private val version: String,
    private val notify: () -> Unit,
    private val onClose: () -> Unit = {},
    private val plan: UpdatePolicy.Plan? = null,
) {
    companion object {
        const val INTERFACE_NAME = "chelaAbout"

        /**
         * The state the page draws, the keys the desktop's aboutState() and the iPhone's
         * AboutHost.state carry. [gateway] is the identity last read off the gateway page,
         * or null, and the page then draws no gateway row rather than a remembered one.
         */
        fun state(version: String, updateStatus: String, facts: JSONArray, gateway: JSONObject?, plan: UpdatePolicy.Plan?): JSONObject =
            JSONObject()
                .put("build", "Version $version")
                .put("updateStatus", updateStatus)
                .put("updateReady", JSONObject.NULL)
                .put("canInstall", plan?.canInstall ?: true)
                .put("autoUpdate", plan?.let { it.action != "manual" } ?: true)
                .put("facts", facts)
                .put("gateway", gateway ?: JSONObject.NULL)

        /** The page's `window.clawDesktop`, over this interface, merged into nothing the page already has. */
        val script: String = """
            (function () {
              var host = window.$INTERFACE_NAME;
              if (!host || window.clawDesktop) { return; }
              var changed = [];
              window.__chelaAboutChanged = function () {
                for (var i = 0; i < changed.length; i += 1) {
                  try { changed[i](); } catch (e) { /* one listener must not stop the others */ }
                }
              };
              window.clawDesktop = {
                about: function () {
                  return new Promise(function (resolve, reject) {
                    try { resolve(JSON.parse(host.state())); } catch (e) { reject(e); }
                  });
                },
                checkUpdates: function () { host.command('checkUpdates'); return Promise.resolve(); },
                openReleases: function () { host.command('openReleases'); return Promise.resolve(); },
                closeOverlay: function () { host.command('closeOverlay'); return Promise.resolve(); },
                onAboutChanged: function (handler) {
                  changed.push(handler);
                  return function () { changed = changed.filter(function (h) { return h !== handler; }); };
                }
              };
            })();
        """.trimIndent()
    }

    @Volatile var updateStatus: String = "No check yet this run."
        private set

    /** The updater's sentences arrive here, and the page is told to read again. */
    fun report(status: String) {
        updateStatus = status
        notify()
    }

    /** Set by MainActivity once the updater exists, so a press reaches it. */
    @Volatile var updater: ApkUpdater? = null

    /** The connected gateway's live identity, as last read off its page; null before a read or with no page. */
    @Volatile var gateway: JSONObject? = null

    /** A fresh read of the gateway arrived: the page is told to draw again. */
    fun gatewayRead(identity: JSONObject?) {
        gateway = identity
        notify()
    }

    @JavascriptInterface
    fun state(): String {
        val facts = JSONArray()
            .put(JSONObject().put("label", "Version").put("value", version))
            .put(JSONObject().put("label", "Channel").put("value", Releases.channelOf(version) ?: "stable"))
            .put(JSONObject().put("label", "System").put("value", "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")"))
            .put(JSONObject().put("label", "Device").put("value", (Build.MANUFACTURER + " " + Build.MODEL).trim()))
        return state(version, updateStatus, facts, gateway, plan).toString()
    }

    @JavascriptInterface
    fun command(name: String) {
        when (name) {
            "checkUpdates" -> {
                val updater = updater
                if (updater == null) report("Updates cannot be checked in this build.") else updater.check(asked = true)
            }
            "openReleases" -> {
                val page = Releases.assets(
                    BundledSpec.text(context.assets, "spec/release.json"),
                    BundledSpec.text(context.assets, "spec/feed.json"),
                    BundledSpec.text(context.assets, "spec/naming.json"),
                    version,
                )?.releaseUrl ?: Releases.releasesPage(BundledSpec.text(context.assets, "spec/naming.json"))
                if (page != null) {
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (e: Exception) {
                        report("The release notes could not be opened.")
                    }
                }
            }
            // About opens over Settings; closing it goes back there.
            "closeOverlay" -> android.os.Handler(android.os.Looper.getMainLooper()).post { onClose() }
        }
    }
}
