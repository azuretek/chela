package com.azuretek.claw.android

import org.json.JSONArray

/**
 * The colour the strips around the gateway page are painted: the page's own background,
 * the seventh rule in core/ui/CONVENTIONS.md ("the colour flows into the strips, from ONE
 * source").
 *
 * The page is laid out inside the system bars (MainActivity pads its root by their
 * insets), so neither strip is the page's to draw: whatever shows above and below it is
 * the app's paint. It is ONE paint, the root's background, so the top and the bottom are
 * the same colour by construction, and the colour is the one the page COMPUTES, read off a
 * probe whose background is `var(--bg)` and converted to sRGB on a one-pixel canvas,
 * because a palette authored in oklch() keeps that space in its computed value (#88). The
 * iPhone's relay is WebView.themeScript, and this answers the same three questions the same
 * way: what is read, how it is converted, and when it is read again.
 *
 * It is read again whenever the page's theme can have moved without a navigation: the
 * attributes the Control UI's theme picker rewrites on its root, the appearance query, and
 * the style tags in its head, which is where an imported custom theme lives and is
 * rewritten in place. The report rides the transport the page already has
 * ([GatewayTransport]), under [MESSAGE_NAME].
 */
object StripColour {
    const val MESSAGE_NAME = "chelaStripColour"

    val script: String = """
        (function () {
          if (window.__chelaStripColour) { return; }
          window.__chelaStripColour = true;
          // A colour as three sRGB channels through a one-pixel canvas, or null. Anything
          // not mostly opaque is no answer: a probe whose token does not exist resolves to
          // a transparent colour, and painting that black would be a guess.
          function srgb(colour) {
            try {
              if (typeof colour !== 'string' || !colour.trim()) { return null; }
              var canvas = document.createElement('canvas');
              canvas.width = 1;
              canvas.height = 1;
              var paint = canvas.getContext('2d');
              if (!paint) { return null; }
              paint.fillStyle = 'rgba(0, 0, 0, 0)';
              paint.fillStyle = colour;
              paint.fillRect(0, 0, 1, 1);
              var px = paint.getImageData(0, 0, 1, 1).data;
              return px[3] > 127 ? [px[0], px[1], px[2]] : null;
            } catch (e) { return null; }
          }
          // The page's background through a real property, so the engine flattens the
          // notation the palette was written in. The probe changes nothing on the page.
          function background() {
            var root = document.documentElement;
            if (!root) { return ''; }
            var probe = document.createElement('span');
            probe.setAttribute('aria-hidden', 'true');
            probe.style.cssText = 'position:fixed;top:-9999px;left:-9999px;height:0;pointer-events:none;background-color:var(--bg)';
            root.appendChild(probe);
            var value = getComputedStyle(probe).backgroundColor;
            probe.remove();
            return value;
          }
          // What the page declares for the appearance in force, for a page that paints
          // its background some way the probe cannot see.
          function declared() {
            var dark = false;
            try { dark = window.matchMedia('(prefers-color-scheme: dark)').matches; } catch (e) {}
            var meta = document.querySelector('meta[name="theme-color"][media*="' + (dark ? 'dark' : 'light') + '"]')
                    || document.querySelector('meta[name="theme-color"]');
            return meta ? (meta.getAttribute('content') || '') : '';
          }
          var last = '';
          function report() {
            try {
              var rgb = srgb(background()) || srgb(declared());
              if (!rgb) { return; }
              var key = rgb.join(',');
              if (key === last) { return; }
              last = key;
              window.webkit.messageHandlers.$MESSAGE_NAME.postMessage(rgb);
            } catch (e) {}
          }
          function watch() {
            report();
            try { window.matchMedia('(prefers-color-scheme: dark)').addEventListener('change', report); } catch (e) {}
            try {
              new MutationObserver(report).observe(document.documentElement, {
                attributes: true,
                attributeFilter: ['data-theme', 'data-theme-mode', 'data-theme-resolved', 'style', 'class']
              });
            } catch (e) {}
            try {
              new MutationObserver(function (changes) {
                for (var i = 0; i < changes.length; i += 1) {
                  var target = changes[i].target;
                  var node = target && target.nodeType === 3 ? target.parentNode : target;
                  if (node && (node.nodeName === 'STYLE' || node.nodeName === 'HEAD')) { report(); return; }
                }
              }).observe(document.head || document.documentElement, { childList: true, subtree: true, characterData: true });
            } catch (e) {}
          }
          // Installed at document start, so the watch begins once the document is parsed,
          // and the colour is read again once its stylesheets have loaded.
          if (document.readyState !== 'loading') { watch(); } else { window.addEventListener('DOMContentLoaded', watch, { once: true }); }
          window.addEventListener('load', report, { once: true });
        })();
    """.trimIndent()

    /** The relay's report as a colour: three channels, each held to 0 to 255; null for anything else. */
    fun parse(body: Any?): Int? {
        val channels = body as? JSONArray ?: return null
        if (channels.length() != 3) return null
        val out = IntArray(3)
        for (i in 0 until 3) {
            val value = channels.opt(i) as? Number ?: return null
            val n = Math.round(value.toDouble()).toInt()
            if (n < 0 || n > 255) return null
            out[i] = n
        }
        return argb(out[0], out[1], out[2])
    }

    /** An opaque colour as Android packs one (ARGB), without android.graphics, so the JVM tests can call it. */
    fun argb(red: Int, green: Int, blue: Int): Int = (0xFF shl 24) or (red shl 16) or (green shl 8) or blue

    /** Whether [colour] is light enough that the system bars' icons must be dark to be read on it. */
    fun isLight(colour: Int): Boolean {
        fun linear(c: Int): Double {
            val s = c / 255.0
            return if (s <= 0.04045) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
        }
        val luminance = 0.2126 * linear((colour shr 16) and 0xFF) + 0.7152 * linear((colour shr 8) and 0xFF) + 0.0722 * linear(colour and 0xFF)
        return luminance > 0.5
    }
}
