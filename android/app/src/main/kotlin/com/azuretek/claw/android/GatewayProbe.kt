package com.azuretek.claw.android

import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Ask an address what it serves, and read the answer through [GatewayIdentity].
 *
 * The Android half of GatewayProbe.swift and of the desktop's probe: the document the
 * address serves, then its health marker, both bounded. The network part is this
 * client's own (HttpURLConnection rather than URLSession or fetch); the decision is
 * the shared rule. Blocking, so it runs off the main thread.
 *
 * A certificate the system does not trust is a failed request here, so it reads as an
 * address that did not answer. The phone's lenient second attempt, which only exists to
 * show a fingerprint in Settings, arrives with the Settings host.
 */
class GatewayProbe(private val identity: GatewayIdentity, private val timeoutMillis: Int = 8000) {

    fun run(raw: String): GatewayIdentity.Verdict {
        val (document, health) = identity.probeTargets(raw)
        if (document == null) return identity.identify(GatewayIdentity.Observed(error = "That is not an http or https address."))
        val page = attempt(document)
        var marker: GatewayIdentity.Response? = null
        for (candidate in health) {
            val answer = attempt(candidate)
            if (answer.response != null) {
                marker = answer.response
                break
            }
        }
        return identity.identify(
            GatewayIdentity.Observed(
                document = page.response,
                health = marker,
                headers = page.headers,
                error = if (page.response == null) page.error else null,
            ),
        )
    }

    private class Attempt(val response: GatewayIdentity.Response?, val headers: Map<String, String>, val error: String?)

    private fun attempt(address: String): Attempt {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(address).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMillis
                readTimeout = timeoutMillis
                useCaches = false
                instanceFollowRedirects = true
            }
            val status = connection.responseCode
            val headers = mutableMapOf<String, String>()
            for ((name, values) in connection.headerFields) {
                if (name != null) headers[name.lowercase()] = values.joinToString(", ")
            }
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            val body = stream?.use { read(it, identity.maxBytes) }
            Attempt(GatewayIdentity.Response(status, headers["content-type"], body), headers, null)
        } catch (e: Exception) {
            Attempt(null, emptyMap(), sentence(e.message ?: e.javaClass.simpleName))
        } finally {
            connection?.disconnect()
        }
    }

    /** At most [limit] bytes, as text: the marker lives on the opening html element, well inside the window. */
    private fun read(stream: InputStream, limit: Int): String {
        val buffer = ByteArray(8192)
        val out = java.io.ByteArrayOutputStream()
        while (out.size() < limit) {
            val n = stream.read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toString("UTF-8")
    }

    private fun sentence(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ""
        val capital = trimmed.substring(0, 1).uppercase() + trimmed.substring(1)
        return if (capital.last() in ".!?:;") capital else "$capital."
    }
}
