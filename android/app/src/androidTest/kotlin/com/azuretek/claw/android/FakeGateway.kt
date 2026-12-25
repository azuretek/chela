package com.azuretek.claw.android

import android.util.Base64
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import org.json.JSONObject

/**
 * A gateway served from inside the instrumented test, on the loopback address.
 *
 * It serves what the app's sign-in reads, and nothing else: a document carrying the
 * Control UI's payload marker, the health marker, and a page script standing in for the
 * Control UI's boot. That script reads the native auth global as the Control UI does,
 * reports what it found and what localStorage held, may mint a device identity, may
 * draw the upstream login gate from the shared selectors, and may open a WebSocket that
 * this server either refuses with the pairing close or keeps open.
 *
 * The iPhone's LoginGateConnectUITests reach the same states through a proxy in front
 * of a real gateway; a server in the test process needs no gateway on the runner, which
 * is what lets the Android leg run these on every pull request.
 */
class FakeGateway(
    private val payloadAttribute: String,
    private val gateMarkup: String? = null,
    private val identityKey: String? = null,
    private val mint: String? = null,
    private val openSocket: Boolean = false,
) : AutoCloseable {
    enum class SocketAnswer { REFUSE_PAIRING, ACCEPT }

    @Volatile var socketAnswer: SocketAnswer = SocketAnswer.REFUSE_PAIRING
    @Volatile var pairingReason: String = "pairing required: device is not approved yet (requestId: req-instrumented-1)"

    /** The request line of every HTTP request served, and the body of every report the page posted. */
    val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val reports: MutableList<JSONObject> = CopyOnWriteArrayList()
    @Volatile var sockets: Int = 0
        private set

    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val open = CopyOnWriteArrayList<Socket>()
    @Volatile private var running = true

    val url: String get() = "http://127.0.0.1:" + server.localPort + "/"

    init {
        thread(isDaemon = true, name = "fake-gateway") {
            while (running) {
                val socket = try { server.accept() } catch (e: Exception) { break }
                open.add(socket)
                thread(isDaemon = true) { serve(socket) }
            }
        }
    }

    override fun close() {
        running = false
        try { server.close() } catch (e: Exception) {}
        for (s in open) try { s.close() } catch (e: Exception) {}
    }

    private fun page(): String {
        val q = { s: String? -> if (s == null) "null" else JsonText.quote(s) }
        return "<!doctype html>\n<html " + payloadAttribute + "=\"instrumented\" lang=\"en\"><head><meta charset=\"utf-8\"><title>gateway</title>\n" +
            "<script>\n(function () {\n" +
            "  var auth = window.__OPENCLAW_NATIVE_CONTROL_AUTH__;\n" +
            "  try { delete window.__OPENCLAW_NATIVE_CONTROL_AUTH__; } catch (e) {}\n" +
            "  var key = " + q(identityKey) + ", mint = " + q(mint) + ", stored = null;\n" +
            "  if (key) { try { stored = window.localStorage.getItem(key); } catch (e) {} }\n" +
            "  if (key && !stored && mint) { try { window.localStorage.setItem(key, mint); } catch (e) {} }\n" +
            "  fetch('/report', { method: 'POST', body: JSON.stringify({ auth: auth === undefined ? null : auth, identityAtBoot: stored, href: String(location.href) }) });\n" +
            (if (gateMarkup != null) "  document.addEventListener('DOMContentLoaded', function () { var holder = document.createElement('div'); holder.innerHTML = " + q(gateMarkup) + "; document.body.appendChild(holder.firstChild); });\n" else "") +
            (if (openSocket) "  window.__socket = new WebSocket('ws://' + location.host + '/ws');\n" else "") +
            "})();\n</script></head><body></body></html>\n"
    }

    private fun serve(socket: Socket) {
        try {
            val input = BufferedInputStream(socket.getInputStream())
            val requestLine = readLine(input) ?: return
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readLine(input) ?: return
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            }
            requests.add(requestLine)
            val path = requestLine.split(" ").getOrElse(1) { "/" }
            val out = socket.getOutputStream()
            when {
                path.startsWith("/ws") && headers["upgrade"].equals("websocket", ignoreCase = true) -> socketHandshake(socket, input, out, headers)
                path.startsWith("/healthz") -> respond(out, 200, "application/json; charset=utf-8", "{\"ok\":true,\"status\":\"live\"}")
                path.startsWith("/report") -> {
                    val length = headers["content-length"]?.toIntOrNull() ?: 0
                    val body = ByteArray(length)
                    var read = 0
                    while (read < length) {
                        val n = input.read(body, read, length - read)
                        if (n < 0) break
                        read += n
                    }
                    try { reports.add(JSONObject(String(body, 0, read, Charsets.UTF_8))) } catch (e: Exception) {}
                    respond(out, 204, "text/plain", "")
                }
                else -> respond(out, 200, "text/html; charset=utf-8", page())
            }
        } catch (e: Exception) {
        } finally {
            // Every answer ends with its connection: an HTTP response says Connection: close,
            // and a held socket only gets here once its reader has stopped.
            try { socket.close() } catch (e: Exception) {}
            open.remove(socket)
        }
    }

    private fun respond(out: OutputStream, status: Int, type: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 " + status + " OK\r\nContent-Type: " + type + "\r\nContent-Length: " + bytes.size +
            "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }

    /** The WebSocket handshake, then the pairing close or an open socket held until the test ends. */
    private fun socketHandshake(socket: Socket, input: InputStream, out: OutputStream, headers: Map<String, String>) {
        val key = headers["sec-websocket-key"] ?: return
        val accept = Base64.encodeToString(
            MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.US_ASCII)),
            Base64.NO_WRAP,
        )
        out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " + accept + "\r\n\r\n").toByteArray(Charsets.US_ASCII))
        out.flush()
        sockets += 1
        if (socketAnswer == SocketAnswer.REFUSE_PAIRING) {
            // The gateway completes the handshake and then closes 1008 with the reason,
            // which is the shape the pairing observer reads.
            Thread.sleep(50)
            val reason = pairingReason.toByteArray(Charsets.UTF_8)
            val payload = byteArrayOf((1008 shr 8).toByte(), (1008 and 0xff).toByte()) + reason
            out.write(byteArrayOf(0x88.toByte(), payload.size.toByte()) + payload)
            out.flush()
            Thread.sleep(200)
            socket.close()
            return
        }
        // Held open: read and discard until the page or the test closes it.
        val sink = ByteArray(1024)
        while (running && input.read(sink) >= 0) Unit
    }

    private fun readLine(input: InputStream): String? {
        val line = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (line.isEmpty()) null else line.toString()
            if (b == '\n'.code) return line.toString().trimEnd('\r')
            line.append(b.toChar())
        }
    }
}
