package com.azuretek.claw.android

import android.content.res.AssetManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * The Control UI's own login gate, and its Connect, ported from core/login-gate-connect.js.
 *
 * The gate is the Control UI's answer to "this client is not connected", and a client
 * with no connection shows one of ITS OWN surfaces rather than a gateway page
 * (core/ui/CONVENTIONS.md, the second rule): the loading cover in its failed state with
 * Try again. So the script in core/spec/login-gate-connect.json, bundled and read
 * through [BundledSpec] and installed as the file holds it, reports the gate's arrival
 * and departure and a press of its Connect, on the pairing observer's channel, and
 * [LoginGateCover] decides what the cover does about each.
 *
 * LoginGateConnectParityTest holds this to the spec the desktop and the iPhone read, and
 * LoginGateConnectTest proves it on a device against a page that draws the gate.
 */
class LoginGateConnect(spec: JSONObject) {
    companion object {
        const val SPEC = "spec/login-gate-connect.json"

        fun bundled(assets: AssetManager): LoginGateConnect = LoginGateConnect(JSONObject(BundledSpec.text(assets, SPEC)))

        private fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }
    }

    /** A report, by the spec's key for it (pressed, rendered, failed, gateShown, gateGone, pageReady), with its title. */
    data class Report(val event: String, val title: String = "")

    /** The script, exactly as the spec holds it. */
    val script: String = spec.getJSONArray("hook").strings().joinToString("\n")

    /** How long a press may go unanswered, and how long the cover is held over the page's own gate. */
    val deadlineMs: Long = spec.getLong("deadlineMs")
    val gateMs: Long = spec.getLong("gateMs")

    private val reports: Map<String, String> = spec.getJSONObject("reports").let { o -> o.keys().asSequence().associateWith { o.getString(it) } }

    /** The selectors that name the upstream gate, for a test that draws one. */
    val selectors: Map<String, String> = spec.getJSONObject("selectors").let { o -> o.keys().asSequence().associateWith { o.getString(it) } }

    /** The report kind the spec names for an event key. */
    fun kind(event: String): String? = reports[event]

    /** Narrow an untrusted report to one the spec names, or null; the title is squeezed and bounded. */
    fun read(kind: String?, title: String?): Report? {
        val event = reports.entries.firstOrNull { it.value == kind }?.key ?: return null
        val squeezed = (title ?: "").split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        return Report(event, if (squeezed.length > 160) squeezed.substring(0, 160) else squeezed)
    }
}

/**
 * What the loading cover does about the login gate's reports, ported from
 * createLoginGateCover in core/login-gate-connect.js and the iPhone's PageCover.
 *
 * A gate that comes up covers the page and, if it is still up after gateMs, fails the
 * cover onto its Try again state; a gate that goes away again lifts it. A press covers
 * the page until the interface rendered, the gate's failure came back, or the deadline
 * passed. page-ready forgets the last document's gate.
 */
class LoginGateCover(
    private val scheduler: Scheduler,
    private val deadlineMs: Long,
    private val gateMs: Long,
    private val cover: () -> Unit,
    private val lift: (String) -> Unit,
    private val fail: (String, String) -> Unit,
) {
    private var pressTimer: Scheduler.Pending? = null
    private var gateTimer: Scheduler.Pending? = null

    var active: Boolean = false
        private set
    var onGate: Boolean = false
        private set

    private fun forgetGate() {
        gateTimer?.cancel()
        gateTimer = null
        onGate = false
    }

    private fun endPress(): Boolean {
        pressTimer?.cancel()
        pressTimer = null
        val was = active
        active = false
        return was
    }

    fun report(report: LoginGateConnect.Report?) {
        if (report == null) return
        when (report.event) {
            "pageReady" -> forgetGate()
            "gateShown" -> {
                if (onGate) return
                onGate = true
                if (active) return
                cover()
                gateTimer = scheduler.schedule(gateMs) {
                    gateTimer = null
                    if (!onGate || active) return@schedule
                    onGate = false
                    fail("gate", report.title)
                }
            }
            "gateGone" -> {
                if (!onGate) return
                val wasPressed = active
                forgetGate()
                if (!wasPressed) lift("gate-gone")
            }
            "pressed" -> {
                if (active) return
                forgetGate()
                active = true
                cover()
                pressTimer = scheduler.schedule(deadlineMs) {
                    pressTimer = null
                    if (endPress()) fail("deadline", "")
                }
            }
            "rendered" -> if (active) {
                forgetGate()
                endPress()
                lift("rendered")
            }
            "failed" -> if (active) {
                forgetGate()
                endPress()
                fail("refused", report.title)
            }
        }
    }

    /** A load of the host's own replaces the page, so whatever the last one was waiting on is void. */
    fun cancel() {
        endPress()
        forgetGate()
    }
}
