package com.azuretek.claw.android

import android.app.Activity
import android.os.Build
import android.webkit.WebView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/**
 * The page's half of native push: the hooks the Control UI calls on
 * `window.openclawShell`, answered here, the Android side of mobile/Nucleo/PushBridge.swift.
 *
 * - `pushRegistration()` resolves with this device's push token, platform and key
 *   ([Push.registration]), or null, and the page registers them with the gateway for
 *   its paired device with `push.native.register` once connected. The first time, it
 *   asks Android for permission to post notifications (Android 13 and later).
 * - `takeAttentionPath()` resolves with the path of a notification the person tapped,
 *   once, or null. The page asks when it starts and again on the
 *   `openclaw:attention-path` event this app dispatches after a tap, so a tap that
 *   launched the app and one that arrived while it ran both open their item.
 *
 * The script also watches the page's own socket for its push.native.register request
 * and the gateway's answer, and posts `{ type: "outcome" }`, which Settings shows
 * ([PushStatus]); it reads frames and never changes one.
 *
 * Both hooks post through the gateway transport's door ([GatewayTransport]), which is
 * restricted to the gateway's origin, so no other page can ask for this device's key;
 * the answer comes back into the page's main frame by id.
 */
class PushBridge(
    private val activity: Activity,
    private val store: SecureStore,
    private val origin: String?,
    private val acceptsClear: Boolean,
    /** This app as the registration names it ([ClientIdentity.registrationClient]). */
    private val client: JSONObject,
    private val webView: () -> WebView?,
) {
    companion object {
        const val MESSAGE_NAME = "chelaPush"
        const val EVENT_ATTENTION_PATH = "openclaw:attention-path"
        const val REGISTER_METHOD = "push.native.register"
        const val PERMISSION_REQUEST = 7201

        /** At document start, before the Control UI reads window.openclawShell as it boots. */
        val script: String = """
            (function () {
              var handlers = window.webkit && window.webkit.messageHandlers;
              var handler = handlers && handlers.$MESSAGE_NAME;
              if (!handler || window.__chelaPushBridge) { return; }
              window.__chelaPushBridge = true;
              var pending = {};
              var seq = 0;
              window.__chelaPushReply = function (id, value) {
                var resolve = pending[id];
                if (!resolve) { return; }
                delete pending[id];
                resolve(value === undefined ? null : value);
              };
              function ask(type) {
                return new Promise(function (resolve) {
                  seq += 1;
                  var id = String(seq);
                  pending[id] = resolve;
                  handler.postMessage({ type: type, id: id });
                  setTimeout(function () { if (pending[id]) { delete pending[id]; resolve(null); } }, 90000);
                });
              }
              var shell = window.openclawShell || {};
              shell.pushRegistration = function () { return ask('registration'); };
              shell.takeAttentionPath = function () { return ask('take-attention-path'); };
              window.openclawShell = shell;

              var METHOD = '$REGISTER_METHOD';
              if (typeof WebSocket === 'undefined' || !WebSocket || !WebSocket.prototype) { return; }
              var proto = WebSocket.prototype;
              var send = proto.send;
              if (typeof send !== 'function') { return; }
              function report(res) {
                var error = (res.error && typeof res.error === 'object') ? res.error : {};
                var details = (error.details && typeof error.details === 'object') ? error.details : {};
                handler.postMessage({
                  type: 'outcome',
                  ok: res.ok === true,
                  code: typeof error.code === 'string' ? error.code : null,
                  message: typeof error.message === 'string' ? error.message : null,
                  reason: typeof details.reason === 'string' ? details.reason : null
                });
              }
              function watch(ws, data) {
                if (typeof data !== 'string' || data.indexOf(METHOD) < 0) { return; }
                var frame = JSON.parse(data);
                if (!frame || frame.type !== 'req' || frame.method !== METHOD || frame.id === undefined) { return; }
                var id = frame.id;
                var listener = function (event) {
                  var res;
                  try { res = JSON.parse(event.data); } catch (e) { return; }
                  if (!res || res.type !== 'res' || res.id !== id) { return; }
                  ws.removeEventListener('message', listener);
                  report(res);
                };
                ws.addEventListener('message', listener);
              }
              proto.send = function chelaPushSend(data) {
                try { watch(this, data); } catch (e) { /* the page's frame goes out whatever happens here */ }
                return send.apply(this, arguments);
              };
            })();
        """.trimIndent()

        /** The path a tap left for the page, held until the page takes it. */
        @Volatile private var pending: String? = null

        /** A notification was tapped: hold its path and tell the page on screen to look. */
        fun open(path: String?, webView: WebView?) {
            if (path.isNullOrEmpty()) return
            pending = path
            webView?.post { webView.evaluateJavascript("window.dispatchEvent(new Event('$EVENT_ATTENTION_PATH'))", null) }
        }

        /** The path a tap left, once. */
        fun take(): String? {
            val path = pending
            pending = null
            return path
        }

        /** The permission answer, handed on by the activity. */
        @Volatile private var permissionAnswer: CountDownLatch? = null

        fun permissionAnswered() {
            permissionAnswer?.countDown()
            permissionAnswer = null
        }
    }

    private val worker = Executors.newSingleThreadExecutor()

    /** One message from the page's script: a hook to answer, or the gateway's answer to report. */
    fun receive(body: JSONObject) {
        val id = body.optString("id")
        when (body.optString("type")) {
            "registration" -> worker.execute {
                val answer = try {
                    askForNotificationsOnce()
                    Push.registration(activity, store, acceptsClear, client)
                } catch (e: Exception) {
                    null
                }
                if (answer != null && origin != null) Push.handedOver(origin)
                reply(id, answer?.toString() ?: "null")
            }
            "take-attention-path" -> reply(id, take()?.let { JsonText.quote(it) } ?: "null")
            "outcome" -> if (origin != null) Push.answered(origin, PushStatus.outcome(body, System.currentTimeMillis()))
        }
    }

    fun close() {
        worker.shutdownNow()
    }

    private fun reply(id: String, value: String) {
        if (id.isEmpty()) return
        val view = webView() ?: return
        view.post { view.evaluateJavascript("window.__chelaPushReply && window.__chelaPushReply(" + JsonText.quote(id) + ", " + value + ")", null) }
    }

    /** Android 13 and later ask the person once; the registration waits, bounded, for the answer. */
    private fun askForNotificationsOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !Push.available) return
        if (Push.notificationsAllowed(activity) || Push.asked(activity)) return
        Push.markAsked(activity)
        val latch = CountDownLatch(1)
        permissionAnswer = latch
        activity.runOnUiThread { activity.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), PERMISSION_REQUEST) }
        latch.await(60, TimeUnit.SECONDS)
        Push.changed()
    }
}

/**
 * The app's word to the page on whether anyone can see it, so the gateway alerts this
 * device through native push while nobody is looking: the same event and answer as
 * mobile/Nucleo/ShellVisibility.swift, `openclaw:shell-visibility` on the page's window
 * with `detail: { visible }`. A page that does not listen (an older Control UI) ignores it.
 */
object ShellVisibility {
    const val EVENT = "openclaw:shell-visibility"

    fun script(visible: Boolean): String =
        "window.dispatchEvent(new CustomEvent(" + JsonText.quote(EVENT) + ", { detail: { visible: " + visible + " } })); true"
}
