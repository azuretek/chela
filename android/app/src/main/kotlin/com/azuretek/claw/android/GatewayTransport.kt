package com.azuretek.claw.android

/**
 * How the gateway page's reports reach this app: the Android half of the channel.
 *
 * The shared scripts post to a host message handler, window.webkit.messageHandlers.<name>,
 * which is what a WKWebView gives the iPhone. Android has none, so this installs one at
 * document start for exactly the names the shared specs post to (the pairing observer's,
 * which the login gate's watcher shares, and the device identity capture's), each one a
 * call through one door, window.chelaGateway.postMessage. That is the desktop's
 * arrangement too (desktop/src/pairing.js, transportPrelude): the client supplies the
 * transport, and the scripts themselves stay one copy, unported. A name the page
 * already has is left alone, and nothing else on window.webkit is touched, so a page
 * that looks for a host handler of its own finds what it found before.
 *
 * The door is a WebMessageListener restricted to the gateway's origin where the web
 * view supports one, and a JavascriptInterface with the same method otherwise.
 */
object GatewayTransport {
    const val DOOR = "chelaGateway"

    private val template: String = """
        (function () {
          if (window.__chelaAndroidTransport) { return; }
          var door = window.DOOR_NAME;
          if (!door || typeof door.postMessage !== 'function') { return; }
          window.__chelaAndroidTransport = true;
          var names = HANDLER_NAMES;
          var webkit = window.webkit || {};
          var handlers = webkit.messageHandlers || {};
          names.forEach(function (name) {
            if (handlers[name]) { return; }
            handlers[name] = {
              postMessage: function (body) {
                try { door.postMessage(JSON.stringify({ name: name, body: body })); } catch (e) {}
              }
            };
          });
          webkit.messageHandlers = handlers;
          try { window.webkit = webkit; } catch (e) {}
        })();
    """.trimIndent()

    /** The document-start script that defines the handlers for [names] over the door. */
    fun prelude(names: List<String>): String =
        template.replace("DOOR_NAME", DOOR).replace("HANDLER_NAMES", JsonText.strings(names))
}
