package com.azuretek.claw.android

import android.content.res.AssetManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * Device pairing, ported from core/pairing.js.
 *
 * The gateway holds a second gate after the token check: a new device is not paired on
 * sight, an operator approves it. A device that passed auth but is not approved is
 * refused at the WebSocket with the policy close 1008 and a reason of the shape
 * "pairing required: <requirement> (requestId: <id>)". The PAGE opens that socket, so
 * the refusal is an event inside the page: the observer script watches the page's own
 * socket and reports the close, and this type reads the report into a state the
 * pairing screen draws.
 *
 * The split is the iPhone's (mobile/Nucleo/PairingState.swift). The parser rules and the
 * phase reducer are ported here and proven against core/fixtures/pairing.json by
 * PairingParityTest. Everything that is data is read from the bundled
 * core/spec/pairing.json through [BundledSpec] rather than written here: the phase
 * names, the policy code, the reason substrings, the id patterns, the cadence, the
 * routes, the copy the screen shows, and the observer script itself, which is installed
 * as the file holds it so there is one copy of it in the tree.
 *
 * What is deliberately NOT collapsed: an auth failure and a network drop. A 1008 close
 * whose reason is not a pairing reason stays an ordinary failure.
 */
class Pairing(spec: JSONObject) {
    companion object {
        const val SPEC = "spec/pairing.json"

        fun bundled(assets: AssetManager): Pairing = Pairing(JSONObject(BundledSpec.text(assets, SPEC)))

        private fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }

        private fun JSONObject.strings(): Map<String, String> = keys().asSequence().associateWith { getString(it) }
    }

    /** The four phases. Their names on the wire are the spec's, read below. */
    enum class Phase { CONNECTING, PAIRING_REQUIRED, AUTHENTICATED, FAILED }

    /** What a pairing close carries: which reason, and the id the operator matches. */
    data class Refusal(val reason: String, val requestId: String?)

    /** A pairing event, mirroring the shared reducer's input. */
    sealed class Event {
        object Connect : Event()
        object Open : Event()
        object Confirm : Event()
        data class Close(val refusal: Refusal?) : Event()
        object Fail : Event()
    }

    private val phases: Map<Phase, String> = spec.getJSONObject("phases").let {
        mapOf(
            Phase.CONNECTING to it.getString("connecting"),
            Phase.PAIRING_REQUIRED to it.getString("pairingRequired"),
            Phase.AUTHENTICATED to it.getString("authenticated"),
            Phase.FAILED to it.getString("failed"),
        )
    }

    /** The WebSocket close code the gateway uses for a policy refusal. */
    val policyCloseCode: Int = spec.getInt("policyCloseCode")

    /** The observer's other report: a socket that had opened has closed, unrefused. */
    val socketClosed: String = spec.getString("socketClosed")

    /** The reconnect cadence while pairing, and the window an open must survive, in milliseconds. */
    val retryMillis: Long = (spec.getJSONObject("timing").getDouble("retrySeconds") * 1000).toLong()
    val confirmMillis: Long = (spec.getJSONObject("timing").getDouble("confirmSeconds") * 1000).toLong()

    private val routing: JSONObject = spec.getJSONObject("routing")
    val routePairingScreen: String = routing.getString("pairingScreen")
    val routeSettingsGateways: String = routing.getString("settingsGateways")
    val routeSettingsTab: String = routing.getString("settingsTab")

    private val reasonSubstrings: Map<String, String> = spec.getJSONObject("reasonSubstrings").strings()
    private val requestIdPattern = Regex(spec.getString("requestIdPattern"))
    private val requestIdInReason = Regex(spec.getString("requestIdInReason"), RegexOption.IGNORE_CASE)
    private val requirements: Map<String, String> = spec.getJSONObject("requirements").strings()

    /** The copy the pairing screen shows, every field as the spec holds it. */
    val copy: Map<String, String> = spec.getJSONObject("copy").strings()

    /** The message-handler name the observer posts to, and the global it falls back to. */
    val messageName: String = spec.getString("messageName")
    val global: String = spec.getString("global")

    /** The observer script, exactly as core/spec/pairing.json holds it. */
    val observerScript: String = spec.getJSONArray("hook").strings().joinToString("\n")

    /**
     * The reason keys in the order they are tried: the longest substring first.
     *
     * core/pairing.js tries the spec's key order, and that order is not a thing a JSON
     * object promises every reader (the reference org.json on the test classpath does not
     * keep it). Longest first is the same answer for the shared substrings, and it is the
     * property the order exists for: a narrower phrasing is never swallowed by a broader
     * one that happens to be inside it.
     */
    private val reasonOrder: List<String> = reasonSubstrings.keys.sortedByDescending { reasonSubstrings.getValue(it).length }

    /** The wire name of a phase. */
    fun name(phase: Phase): String = phases.getValue(phase)

    /** The phase a wire name names, or null for one this client cannot hold (the fixture's idle). */
    fun phase(name: String): Phase? = phases.entries.firstOrNull { it.value == name }?.key

    /** Whether a reason is one the contract knows. */
    fun isKnownReason(reason: String): Boolean = reasonSubstrings.containsKey(reason)

    /** Pull a requestId out of a close reason, held to the spec's id pattern, or null. */
    fun readRequestId(reason: String?): String? {
        if (reason == null) return null
        val candidate = requestIdInReason.find(reason)?.groupValues?.getOrNull(1) ?: return null
        return if (requestIdPattern.containsMatchIn(candidate)) candidate else null
    }

    /** Read a close into a refusal, or null: pairing is the policy code AND a pairing reason. */
    fun readPairingClose(code: Int?, reason: String?): Refusal? {
        if (code != policyCloseCode) return null
        val text = (reason ?: "").trim().lowercase()
        if (text.isEmpty()) return null
        val matched = reasonOrder.firstOrNull { text.contains(reasonSubstrings.getValue(it)) } ?: return null
        return Refusal(matched, readRequestId(reason))
    }

    /**
     * The next phase. A connect or an open while the pairing screen is up HOLDS it (the
     * anti-flap and anti-flicker rules), and only a confirm, an open that survived the
     * settle window, takes it down.
     */
    fun nextPhase(phase: Phase, event: Event): Phase = when (event) {
        Event.Connect -> if (phase == Phase.PAIRING_REQUIRED) Phase.PAIRING_REQUIRED else Phase.CONNECTING
        Event.Open -> if (phase == Phase.PAIRING_REQUIRED) Phase.PAIRING_REQUIRED else Phase.AUTHENTICATED
        Event.Confirm -> if (phase == Phase.PAIRING_REQUIRED) Phase.AUTHENTICATED else phase
        is Event.Close -> if (event.refusal != null) Phase.PAIRING_REQUIRED else Phase.FAILED
        Event.Fail -> Phase.FAILED
    }

    /** Where a pairing close sends the reader: the pairing screen on a first connect, Settings on a revocation. */
    fun route(fromPhase: Phase, toPhase: Phase = Phase.PAIRING_REQUIRED): String? {
        if (toPhase != Phase.PAIRING_REQUIRED) return null
        return if (fromPhase == Phase.AUTHENTICATED) routeSettingsGateways else routePairingScreen
    }

    /** The approve command the operator runs on the gateway host. */
    fun approveCommand(requestId: String?): String {
        val valid = requestId != null && requestIdPattern.containsMatchIn(requestId)
        return if (valid) copy.getValue("commandWithId").replace("{requestId}", requestId!!) else copy.getValue("commandNoId")
    }

    /** The requirement sentence for a reason, with the general one as the fallback. */
    fun requirement(reason: String): String = requirements[reason] ?: requirements["not-paired"] ?: ""

    /** A refusal built from an untrusted report: an unknown reason narrows to the general one, a bad id to none. */
    fun refusalFromReport(reason: String?, requestId: String?): Refusal = Refusal(
        if (reason != null && isKnownReason(reason)) reason else "not-paired",
        requestId?.let { readRequestId("(requestId: $it)") },
    )
}

/**
 * The live pairing state the pairing screen observes, ported from the iPhone's
 * PairingState and the desktop's createState.
 *
 * It holds the phase and, while pairing, the refusal; it runs the reconnect cadence
 * while the screen is up (the page's own socket retry cannot be relied on to pick up an
 * approval) and the settle window an open must survive before it counts as one. Both
 * durations are the spec's, and both timers go through the injected [Scheduler].
 */
class PairingState(
    private val pairing: Pairing,
    private val scheduler: Scheduler,
    private val onChange: () -> Unit = {},
    private val onRetry: () -> Unit = {},
) {
    var phase: Pairing.Phase = Pairing.Phase.CONNECTING
        private set
    var refusal: Pairing.Refusal? = null
        private set

    /** Where this stay in pairing-required sends the reader, or null outside it. */
    var route: String? = null
        private set

    /** How many reconnect beats have fired; each one asks the host to reload the page. */
    var retryTick: Int = 0
        private set

    private var enteredFrom: Pairing.Phase = Pairing.Phase.CONNECTING
    private var retry: Scheduler.Pending? = null
    private var confirm: Scheduler.Pending? = null

    val isPairing: Boolean get() = phase == Pairing.Phase.PAIRING_REQUIRED

    /** The command shown for the current refusal, and its one-line requirement. */
    val approveCommand: String get() = pairing.approveCommand(refusal?.requestId)
    val requirement: String get() = pairing.requirement(refusal?.reason ?: "not-paired")

    /** Whether a retry beat or a settle window is armed; a state off the pairing screen holds neither. */
    val armed: Boolean get() = retry != null || confirm != null

    private fun move(next: Pairing.Phase) {
        if (next == Pairing.Phase.PAIRING_REQUIRED && phase != Pairing.Phase.PAIRING_REQUIRED) enteredFrom = phase
        phase = next
        route = pairing.route(enteredFrom, next)
    }

    /** A connect attempt is starting; a retry under the pairing screen holds it, refusal and cadence included. */
    fun connecting() {
        val next = pairing.nextPhase(phase, Pairing.Event.Connect)
        move(next)
        if (next != Pairing.Phase.PAIRING_REQUIRED) {
            refusal = null
            stopRetry()
        }
        onChange()
    }

    /** The page's session socket opened; under the pairing screen it is unconfirmed until the window passes. */
    fun opened() {
        val next = pairing.nextPhase(phase, Pairing.Event.Open)
        move(next)
        if (next == Pairing.Phase.PAIRING_REQUIRED) {
            startConfirm()
        } else {
            refusal = null
            stopRetry()
            stopConfirm()
        }
        onChange()
    }

    /** The socket closed; a pairing close cancels any settle window first, so the screen cannot clear behind it. */
    fun closed(refusal: Pairing.Refusal?) {
        stopConfirm()
        move(pairing.nextPhase(phase, Pairing.Event.Close(refusal)))
        this.refusal = refusal
        if (isPairing) startRetry() else stopRetry()
        onChange()
    }

    /** The load itself failed: the network state, not the approval one, so no cadence runs for it. */
    fun failed() {
        move(pairing.nextPhase(phase, Pairing.Event.Fail))
        refusal = null
        stopRetry()
        stopConfirm()
        onChange()
    }

    /** Stop every timer, for a host that is going away. */
    fun stop() {
        stopRetry()
        stopConfirm()
    }

    private fun startRetry() {
        if (retry != null || pairing.retryMillis <= 0) return
        retry = scheduler.schedule(pairing.retryMillis) {
            retry = null
            if (!isPairing) return@schedule
            retryTick += 1
            onRetry()
            startRetry()
        }
    }

    private fun stopRetry() {
        retry?.cancel()
        retry = null
    }

    private fun startConfirm() {
        stopConfirm()
        if (pairing.confirmMillis <= 0) return
        confirm = scheduler.schedule(pairing.confirmMillis) {
            confirm = null
            if (!isPairing) return@schedule
            move(pairing.nextPhase(phase, Pairing.Event.Confirm))
            refusal = null
            stopRetry()
            onChange()
        }
    }

    private fun stopConfirm() {
        confirm?.cancel()
        confirm = null
    }
}
