package com.azuretek.claw.android

import android.content.res.AssetManager
import org.json.JSONObject

/**
 * The wake and reconnect rule, read from core/spec/wake.json and never ported.
 *
 * Each client only REPORTS its own events, by the names the spec's platformEvents table
 * gives it; the table decides what happens. On Android those are the activity leaving
 * and coming back to the front (onStop, onStart), the default network going and coming
 * back (ConnectivityManager), and the page's own session signing in. A reconnect asks
 * the page's own transport to recheck its socket without replacing the document
 * ([GatewaySession.resumed]), which is the reconnect on resume.
 *
 * WakeRuleParityTest walks the same event orders the iPhone's WakeRuleTests and
 * core/test/wake.test.js walk, through this client's own platform names.
 */
class WakeRule(spec: JSONObject) {
    companion object {
        const val SPEC = "spec/wake.json"
        const val PLATFORM = "android"

        fun bundled(assets: AssetManager): WakeRule = WakeRule(JSONObject(BundledSpec.text(assets, SPEC)))
    }

    val initial: String = spec.getString("initial")
    private val transitions: JSONObject = spec.getJSONObject("transitions")
    private val events: JSONObject? = spec.getJSONObject("platformEvents").optJSONObject(PLATFORM)

    /** The next state and the action it asks for; an unknown state or event changes nothing. */
    fun step(state: String, event: String): Pair<String, String> {
        val cell = transitions.optJSONObject(state)?.optJSONArray(event) ?: return state to "none"
        if (cell.length() != 2) return state to "none"
        return cell.getString(0) to cell.getString(1)
    }

    /** The rule's event for one of this client's raw platform events, or null. */
    fun event(raw: String): String? {
        val table = events ?: return null
        for (name in table.keys()) {
            val raws = table.getJSONArray(name)
            if ((0 until raws.length()).any { raws.getString(it) == raw }) return name
        }
        return null
    }
}

/**
 * The rule's live state for this app, and the reconnect it asks for. The iPhone's
 * WakeMonitor. The log is the caller's, so the rule runs the same on a device and in a
 * JVM test.
 */
class WakeMonitor(private val rule: WakeRule, private val log: (String) -> Unit = {}) {
    var state: String = rule.initial
        private set

    var reconnect: () -> Unit = {}

    /** Report one platform event; answers the action the rule took. */
    fun report(raw: String): String {
        val event = rule.event(raw) ?: return "none"
        val (next, action) = rule.step(state, event)
        if (next != state || action != "none") log("$raw: $state -> $next ($action)")
        state = next
        if (action == "reconnect") reconnect()
        return action
    }
}
