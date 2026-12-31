package com.azuretek.claw.android

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/**
 * The Android half of the contract the shared Settings page talks to.
 *
 * core/ui/settings.js is the same file the desktop and the iPhone load. It calls
 * window.clawSettings.invoke(command, args) and .on(event, handler), and this is what
 * answers: one `when` over the command names core/spec/settings.json gives the
 * `android` client, plus the event the page re-reads on. The commands implemented here
 * are exactly those and no others, which SettingsSpecParityTest asserts by reading the
 * spec and this file, the iPhone's SettingsSpecTests rule: a command the page can
 * reach and this host does not answer would be a button that does nothing.
 *
 * The reply path is the iPhone's: the page's invoke posts {id, command, args} through
 * one JavascriptInterface door, the command runs on the main thread (a gateway test on
 * a worker, since it is network), and the answer arrives as a call back into
 * window.__clawSettingsReply with the id it was asked under, so several commands can be
 * in flight at once, which the page does.
 *
 * Everything this client does NOT have is absent from the page rather than answered
 * with a shrug: the settings spec lists each absence with its reason.
 */
class SettingsHost(
    private val store: GatewayStore,
    private val connection: ConnectionState,
    private val probe: GatewayProbe,
    private val surfaceSpec: String,
    private val product: String,
    private val build: String,
    private val actions: Actions,
    private val icons: AppIconHost,
    /** The push row for the active gateway ([PushStatus]), composed by the host the way the iPhone's is. */
    private val push: () -> JSONObject? = { null },
    /** The pairing code reader (core/spec/pairing-code.json); a host without one cannot pair with a code. */
    private val pairing: PairingCode? = null,
) {
    companion object {
        /** The same gateway address, by scheme, host, port and path, so a code for a listed gateway picks it. */
        fun sameAddress(a: String, b: String): Boolean = try {
            val left = java.net.URI(a)
            val right = java.net.URI(b)
            fun path(u: java.net.URI) = (u.rawPath ?: "").trimEnd('/')
            left.scheme.equals(right.scheme, ignoreCase = true) &&
                left.host.equals(right.host, ignoreCase = true) &&
                left.port == right.port &&
                path(left) == path(right)
        } catch (_: Exception) {
            false
        }

        const val CLIENT = "android"
        const val INTERFACE_NAME = "chelaSettings"

        /**
         * The document-start bootstrap: window.clawSettings over the door, and the two
         * presentation facts the page reads off its host object, whether it is the whole
         * screen ([asPage]) and which tab it opens on ([tab]).
         */
        fun bootstrap(asPage: Boolean, tab: String?): String {
            val tabLiteral = tab?.let { JsonText.quote(it) } ?: "null"
            return """
                (function () {
                  if (window.clawSettings) { return; }
                  var door = window.$INTERFACE_NAME;
                  var pending = {};
                  var listeners = {};
                  var seq = 0;
                  window.__clawSettingsReply = function (id, ok, value, error) {
                    var entry = pending[id];
                    if (!entry) { return; }
                    delete pending[id];
                    if (ok) { entry.resolve(value); } else { entry.reject(new Error(error || 'command failed')); }
                  };
                  window.__clawSettingsEmit = function (event) {
                    var list = listeners[event] || [];
                    for (var i = 0; i < list.length; i += 1) {
                      try { list[i](); } catch (e) { /* one listener must not stop the others */ }
                    }
                  };
                  window.clawSettings = {
                    asPage: $asPage,
                    tab: $tabLiteral,
                    invoke: function (command, args) {
                      return new Promise(function (resolve, reject) {
                        seq += 1;
                        var id = String(seq);
                        pending[id] = { resolve: resolve, reject: reject };
                        try {
                          door.post(JSON.stringify({ id: id, command: String(command), args: args || [] }));
                        } catch (e) {
                          delete pending[id];
                          reject(e);
                        }
                      });
                    },
                    on: function (event, fn) {
                      listeners[event] = listeners[event] || [];
                      listeners[event].push(fn);
                    }
                  };
                })();
            """.trimIndent()
        }
    }

    /** What the page's commands ask of the shell around it. */
    interface Actions {
        /** Take the surface away, when there is a gateway page behind it to reveal. */
        fun close()

        /** Load the active gateway; the surface closes itself first, as on the iPhone. */
        fun connect()

        /** Open the shared About page over this surface. */
        fun openAbout()

        /** Take the reader to the Control UI's own settings, and close this surface once that has painted. */
        fun openControlUiSettings()

        /** Open this app's notification settings in Android Settings, from the push row while notifications are off. */
        fun openNotificationSettings() {}
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    /** Where replies and events are delivered: the page's own web view, set by [SettingsSurface]. */
    var deliver: (String) -> Unit = {}

    @JavascriptInterface
    fun post(json: String) {
        val message = try { JSONObject(json) } catch (e: Exception) { return }
        val id = message.optString("id")
        val command = message.optString("command")
        val args = message.optJSONArray("args") ?: JSONArray()
        if (id.isEmpty()) return
        main.post { run(id, command, args) }
    }

    /** Raise one of the events the page listens for, which makes it re-read its state. */
    fun emit(event: String) {
        deliver("window.__clawSettingsEmit && window.__clawSettingsEmit(" + JsonText.quote(event) + ")")
    }

    fun close() {
        worker.shutdownNow()
    }

    // MARK: the commands

    private fun run(id: String, command: String, args: JSONArray) {
        when (command) {
            "state" -> reply(id, state())

            "testGateway" -> {
                val address = args.optString(0, "")
                worker.execute {
                    val answer = test(address)
                    main.post { reply(id, answer) }
                }
            }

            "addGateway" -> {
                val entry = args.optJSONObject(0) ?: JSONObject()
                val added = store.add(entry.optString("label", ""), entry.optString("url", ""))
                // A refusal stores nothing and is reported in `saved`, so the page says so
                // rather than reporting a gateway that does not exist.
                if (added == null) {
                    reply(id, refusedState())
                } else {
                    // The entry that was created, so the page stores the credential typed into
                    // the same form against the id this host just assigned.
                    reply(id, state().put("added", added.toJson()))
                }
            }

            "updateGateway" -> {
                val patch = args.optJSONObject(1) ?: JSONObject()
                store.update(
                    args.optString(0, ""),
                    if (patch.has("label") && !patch.isNull("label")) patch.getString("label") else null,
                    if (patch.has("url") && !patch.isNull("url")) patch.getString("url") else null,
                )
                reply(id, state())
            }

            "removeGateway" -> {
                store.remove(args.optString(0, ""))
                reply(id, state())
            }

            "setCredentials" -> {
                val gatewayId = args.optString(0, "")
                val patch = args.optJSONObject(1) ?: JSONObject()
                var saved = JSONObject().put("ok", true).put("error", JSONObject.NULL)
                for (field in GatewayStore.FIELDS) {
                    if (!patch.has(field) || patch.isNull(field)) continue
                    if (!store.setCredential(gatewayId, field, patch.optString(field, ""))) {
                        saved = JSONObject().put("ok", false).put("error", "The Android Keystore refused to store that. Try again.")
                        break
                    }
                }
                reply(id, state().put("saved", saved))
            }

            "connect" -> {
                store.setActive(args.optString(0, ""))
                actions.connect()
                reply(id, state())
            }

            "pairWithCode" -> reply(id, pair(args.optString(0, "")))

            // One preference per call, the page's commitSetting, and only the two this client
            // shows. The icon choice is normalised on the way in, so a value the spec does not
            // offer reads as auto, and the launcher follows it as the app leaves the screen
            // (AppIconHost.leaving). The context switch is read defensively, as the iPhone
            // reads it, and the gateway page follows it at once (followPromptMetadata).
            "saveSettings" -> {
                val patch = args.optJSONObject(0) ?: JSONObject()
                if (patch.has("appIcon")) icons.choice = patch.optString("appIcon", icons.icons.auto)
                val promptMetadata = patch.opt("promptMetadata")
                if (promptMetadata is Boolean) store.setPromptMetadata(promptMetadata)
                reply(id, state())
            }

            "closeSettings" -> {
                actions.close()
                reply(id, JSONObject.NULL)
            }

            "openControlUiSettings" -> {
                actions.openControlUiSettings()
                reply(id, JSONObject.NULL)
            }

            "openAbout" -> {
                actions.openAbout()
                reply(id, JSONObject.NULL)
            }

            "openNotificationSettings" -> {
                actions.openNotificationSettings()
                reply(id, JSONObject.NULL)
            }

            // The one answer that is not a state: the page only asks for a command this
            // client's spec declares, so reaching here is a bug in this switch or the spec.
            else -> fail(id, "clawSettings: no such command on this client: $command")
        }
    }

    /** A gateway test in the shape the page reads: ok, status, message and fingerprint. */
    private fun test(address: String): JSONObject {
        if (Gateway.parse(address, "test") == null) {
            return JSONObject().put("ok", false).put("status", JSONObject.NULL)
                .put("message", "That is not an address this app can load.").put("fingerprint", JSONObject.NULL)
        }
        val verdict = probe.run(Gateway.parse(address, "test")!!.url)
        return JSONObject()
            .put("ok", verdict.ok)
            .put("status", verdict.status ?: JSONObject.NULL)
            .put("message", verdict.message)
            .put("fingerprint", JSONObject.NULL)
            .put("identity", JSONObject().put("accepted", verdict.ok).put("strength", verdict.strength?.name?.lowercase() ?: JSONObject.NULL))
    }

    // MARK: the state

    /**
     * Everything the page renders from: the same keys the desktop's currentState() and the
     * iPhone's SettingsHost.state carry, because the page is one file. A key this client
     * has no answer for is null rather than missing.
     */
    fun state(): JSONObject {
        val activeId = store.config.activeGatewayId
        val gateways = JSONArray()
        for (gateway in store.gateways) {
            val status = connection.status(gateway, gateway.id == activeId)
            gateways.put(
                gateway.toJson()
                    .put(
                        "credentials",
                        JSONObject()
                            .put("hasToken", store.hasCredential(gateway.id, "token"))
                            .put("hasPassword", store.hasCredential(gateway.id, "password"))
                            .put("pairedDevice", store.hasCredential(gateway.id, GatewayStore.PAIRED_DEVICE))
                            .put("headers", JSONArray()),
                    )
                    .put("status", JSONObject().put("tone", status.tone).put("label", status.label).put("detail", status.detail ?: JSONObject.NULL)),
            )
        }
        return JSONObject()
            .put("client", CLIENT)
            .put("surface", JSONObject(surfaceSpec))
            .put("gateways", gateways)
            .put("activeGatewayId", activeId ?: JSONObject.NULL)
            // The words the page's pairing group draws, from core/spec/pairing-code.json.
            .put("pairingCode", pairing?.copy ?: JSONObject.NULL)
            .put(
                "connection",
                JSONObject()
                    .put("gatewayId", connection.gatewayId ?: JSONObject.NULL)
                    .put("phase", connection.phase.name.lowercase())
                    .put("error", JSONObject.NULL),
            )
            .put("settings", JSONObject().put("promptMetadata", store.config.promptMetadata).put("appIcon", icons.choice))
            // The list the icon choice is picked from, the desktop's iconChoices, from the
            // bundled spec, because the page cannot import core/app-icons.js.
            .put("iconChoices", icons.choices())
            // Read only by the Certificates tab, which this client does not have; sent because
            // the page reads it unconditionally while drawing that panel.
            .put("trustedCerts", JSONObject(store.config.trustedCerts))
            .put("certOffers", JSONArray())
            .put("secretsAvailable", true)
            .put("secretsError", JSONObject.NULL)
            .put("appName", product)
            .put("build", build)
            .put("runtime", "Android " + Build.VERSION.RELEASE)
            .put("configPath", JSONObject.NULL)
            .put("versions", JSONObject.NULL)
            // This client installs its own updates (ApkUpdate.kt); the page shows the
            // switch only where the spec grants it, which is the desktop.
            .put("updates", JSONObject().put("canInstall", true).put("reason", JSONObject.NULL))
            .put("platform", CLIENT)
            .put("push", push() ?: JSONObject.NULL)
    }

    /**
     * Pairs with a pasted pairing code (core/spec/pairing-code.json): the gateway at the code's
     * address, added when the list has none, made active and loaded with the code's bootstrap
     * token handed to that one load. The answer never carries the code back, and the token is
     * held in memory only.
     */
    private fun pair(text: String): JSONObject {
        val reader = pairing ?: return state().put("paired", JSONObject().put("ok", false).put("error", "This build cannot pair with a code."))
        return when (val read = reader.read(text, System.currentTimeMillis())) {
            is PairingCode.Reading.Refused ->
                state().put("paired", JSONObject().put("ok", false).put("error", reader.message(read.reason)))
            is PairingCode.Reading.Ok -> {
                val uri = java.net.URI(read.gatewayUrl)
                val host = uri.host + if (uri.port >= 0) ":" + uri.port else ""
                val gateway = store.gateways.firstOrNull { sameAddress(it.url, read.gatewayUrl) }
                    ?: store.add(host, read.gatewayUrl)
                if (gateway == null) {
                    state().put("paired", JSONObject().put("ok", false).put("error", reader.message("refused")))
                } else {
                    store.holdPairingToken(gateway.id, read.bootstrapToken, read.expiresAtMs)
                    store.setActive(gateway.id)
                    actions.connect()
                    state().put("paired", JSONObject().put("ok", true).put("id", gateway.id).put("host", host))
                }
            }
        }
    }

    private fun refusedState(): JSONObject = state().put(
        "saved",
        JSONObject().put("ok", false).put("error", "That is not an address this app can load. Use a host name, or a full http or https URL."),
    )

    // MARK: replying

    private fun reply(id: String, value: Any) {
        deliver("window.__clawSettingsReply(" + JsonText.quote(id) + ", true, " + JSONObject.wrap(value).let { if (it == JSONObject.NULL) "null" else it.toString() } + ", null)")
    }

    private fun fail(id: String, message: String) {
        deliver("window.__clawSettingsReply(" + JsonText.quote(id) + ", false, null, " + JsonText.quote(message) + ")")
    }
}
