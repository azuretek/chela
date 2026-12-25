package com.azuretek.claw.android

import android.content.res.AssetManager
import org.json.JSONObject

/**
 * The connection phase, its reducer and the Settings row's words, ported from
 * core/connection.js.
 *
 * The phase names, the pending row's two sentences and the error-code hints are read
 * from core/spec/connection.json, bundled and read through [BundledSpec]; the row
 * labels and the reducer's moves are the shared module's, case for case. That includes
 * the move that matters on screen: a connect or a page load while the phase is pending
 * HOLDS pending, so a device waiting for approval does not flicker through Connecting
 * and Connected once per pairing retry, and only a confirm (a socket that survived the
 * pairing settle window) moves it on.
 *
 * ConnectionParityTest holds this to core/fixtures/connection.json, the file
 * core/test/fixtures.test.js and ConnectionStateTests.swift assert.
 */
class Connection(spec: JSONObject) {
    companion object {
        const val SPEC = "spec/connection.json"

        fun bundled(assets: AssetManager): Connection = Connection(JSONObject(BundledSpec.text(assets, SPEC)))

        /**
         * The Chromium net error a WebView's failure description names, for the hint
         * table. Android hands its client a WebViewClient code and a description such as
         * net::ERR_NAME_NOT_RESOLVED, where the desktop gets the net code itself, so the
         * name is read back to the code the shared table is keyed by.
         */
        private val NET_CODES = mapOf(
            "ERR_ABORTED" to -3,
            "ERR_CONNECTION_REFUSED" to -102,
            "ERR_NAME_NOT_RESOLVED" to -105,
            "ERR_INTERNET_DISCONNECTED" to -106,
            "ERR_ADDRESS_UNREACHABLE" to -109,
            "ERR_CONNECTION_TIMED_OUT" to -118,
            "ERR_CERT_COMMON_NAME_INVALID" to -200,
            "ERR_CERT_DATE_INVALID" to -201,
            "ERR_INSECURE_RESPONSE" to -501,
        )

        fun netCode(description: String?): Int? {
            val name = Regex("ERR_[A-Z_]+").find(description ?: "")?.value ?: return null
            return NET_CODES[name]
        }
    }

    enum class Phase { IDLE, CONNECTING, CONNECTED, FAILED, PENDING }

    /** A reducer input, mirroring the event types nextPhase takes; [UNKNOWN] is its default branch. */
    enum class Event { PENDING, CONNECT, CONNECTED, CONFIRM, FAILED, UNKNOWN }

    data class Status(val tone: String, val label: String, val detail: String?)

    data class Failure(val code: Int?, val description: String?)

    private val phases: Map<Phase, String> = spec.getJSONObject("phases").let {
        mapOf(
            Phase.IDLE to it.getString("idle"),
            Phase.CONNECTING to it.getString("connecting"),
            Phase.CONNECTED to it.getString("connected"),
            Phase.FAILED to it.getString("failed"),
            Phase.PENDING to it.getString("pending"),
        )
    }
    val pendingLabel: String = spec.getString("pendingLabel")
    val pendingDetail: String = spec.getString("pendingDetail")
    val errAborted: Int = spec.getInt("errAborted")
    private val hints: Map<String, String> = spec.getJSONObject("hints").let { h -> h.keys().asSequence().associateWith { h.getString(it) } }

    fun name(phase: Phase): String = phases.getValue(phase)

    fun phase(name: String): Phase? = phases.entries.firstOrNull { it.value == name }?.key

    fun event(type: String?): Event = when (type) {
        "pending" -> Event.PENDING
        "connect" -> Event.CONNECT
        "connected" -> Event.CONNECTED
        "confirm" -> Event.CONFIRM
        "failed" -> Event.FAILED
        else -> Event.UNKNOWN
    }

    /** The sentence for a failure: the spec's hint for its code, else what the platform said, else the fallback. */
    fun hint(failure: Failure?): String =
        hints[failure?.code?.toString()] ?: failure?.description?.takeIf { it.isNotEmpty() } ?: "The gateway did not respond."

    /** The hint, with the platform's own description after it when that adds something. */
    fun reason(failure: Failure?): String {
        if (failure == null) return hint(null)
        val sentence = hint(failure)
        val description = failure.description
        if (description.isNullOrEmpty() || sentence == description) return sentence
        return "$sentence ($description)"
    }

    /**
     * What one gateway's row says. A certificate offer outranks every phase (this client
     * has none yet, and the fixture's cases are reproduced for the shape), an inactive
     * row says nothing about the phase, and an unknown phase reads as not connected.
     */
    fun status(isActive: Boolean, phase: Phase?, certOfferChanged: Boolean? = null): Status {
        if (certOfferChanged != null) {
            return if (certOfferChanged) {
                Status("err", "Certificate changed", "This host is presenting a different certificate than the one that was trusted. Review it above.")
            } else {
                Status("warn", "Certificate not trusted", "Review the certificate above to connect to this gateway.")
            }
        }
        if (!isActive) return Status("muted", "Not connected", null)
        return when (phase) {
            Phase.PENDING -> Status("warn", pendingLabel, pendingDetail)
            Phase.CONNECTED -> Status("ok", "Connected", null)
            Phase.CONNECTING -> Status("muted", "Connecting...", null)
            Phase.FAILED -> Status("err", "Cannot connect", null)
            else -> Status("muted", "Not connected", null)
        }
    }

    /** What the connection notice says: failureNotice() in core/connection.js, the words the banner draws. */
    data class FailureNotice(val tone: String, val message: String, val detail: String, val action: NoticeAction)

    fun failureNotice(label: String?, failure: Failure?): FailureNotice = FailureNotice(
        "error",
        "Cannot connect to " + (label?.ifEmpty { null } ?: "the gateway"),
        reason(failure),
        NoticeAction("Open Settings", "settings"),
    )

    /** The next phase, given the phase now and what just happened: the reducer in core/connection.js. */
    fun nextPhase(phase: Phase, event: Event): Phase = when (event) {
        Event.PENDING -> Phase.PENDING
        Event.CONNECT -> if (phase == Phase.PENDING) Phase.PENDING else Phase.CONNECTING
        Event.CONNECTED -> if (phase == Phase.PENDING) Phase.PENDING else Phase.CONNECTED
        Event.CONFIRM -> if (phase == Phase.PENDING) Phase.CONNECTED else phase
        Event.FAILED -> Phase.FAILED
        Event.UNKNOWN -> phase
    }
}

/**
 * The app's one connection, for the Settings rows: the phase and which gateway it is
 * about, moved only through [Connection.nextPhase]. The iPhone's ConnectionState.
 */
class ConnectionState(private val connection: Connection, private val onChange: () -> Unit = {}) {
    var phase: Connection.Phase = Connection.Phase.IDLE
        private set
    var gatewayId: String? = null
        private set

    /** Listeners beyond the first, for the Settings page that opens after this was made. */
    val listeners = mutableListOf<() -> Unit>()

    private fun move(id: String?, event: Connection.Event) {
        if (id != null) gatewayId = id
        phase = connection.nextPhase(phase, event)
        onChange()
        listeners.forEach { it() }
    }

    fun connecting(id: String) = move(id, Connection.Event.CONNECT)
    fun connected(id: String) = move(id, Connection.Event.CONNECTED)
    fun pending(id: String) = move(id, Connection.Event.PENDING)
    fun confirm() = move(null, Connection.Event.CONFIRM)
    fun failed(id: String) = move(id, Connection.Event.FAILED)

    /** What one gateway's row says, the shared status() for the phase this holds. */
    fun status(gateway: Gateway, active: Boolean): Connection.Status =
        connection.status(isActive = active, phase = phase)
}
