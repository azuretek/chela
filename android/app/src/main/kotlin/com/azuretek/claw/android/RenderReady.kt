package com.azuretek.claw.android

import android.content.res.AssetManager
import org.json.JSONObject

/**
 * Whether a loaded page has PAINTED, read from the bundled core/spec/render-ready.json.
 *
 * A finished load is not a page on screen: the Control UI builds itself after its load
 * event, so a cover taken down on onPageFinished shows an empty web view first. The
 * spec owns the probe, an expression that settles once the first contentful paint has
 * been presented, and the backstop for a page that never reports one. The desktop runs
 * the probe through core/render-ready.js and the iPhone through PageCover.swift; this
 * client evaluates the same bytes ([installation]) and is told the answer over the
 * gateway transport, because evaluateJavascript cannot await a promise.
 */
class RenderReady(spec: JSONObject) {
    companion object {
        const val SPEC = "spec/render-ready.json"

        /** The host handler the probe's answer is posted to, defined by [GatewayTransport]. */
        const val MESSAGE_NAME = "chelaRenderReady"

        fun bundled(assets: AssetManager): RenderReady = RenderReady(JSONObject(BundledSpec.text(assets, SPEC)))
    }

    /** The probe, or null when the build bundled no spec, in which case nothing waits on a paint. */
    val probe: String? = spec.optJSONArray("probe")?.let { lines -> (0 until lines.length()).joinToString("\n") { lines.getString(it) } }?.ifEmpty { null }

    /** How long a cover is held for a page that never reports a paint. */
    val backstopMs: Long = spec.optLong("backstopMs", 4000)

    /**
     * The statement that runs the probe on the page and posts [generation] back once it
     * settles, painted or not: a probe that rejects is an answer too, as it is for
     * createCoverGate's probe-failed.
     */
    fun installation(generation: Int): String? {
        val probe = probe ?: return null
        return "(function () { var post = function (how) { try { window.webkit.messageHandlers." + MESSAGE_NAME +
            ".postMessage({ generation: " + generation + ", how: how }); } catch (e) {} };" +
            " try { Promise.resolve(" + probe + ").then(function () { post('rendered'); }, function () { post('probe-failed'); }); }" +
            " catch (e) { post('probe-failed'); } })();"
    }
}

/**
 * Holds a cover until the page under it has rendered: createCoverGate in
 * core/render-ready.js, and the iPhone's PageCover.loaded.
 *
 * [loaded] is called where the cover used to come down. It runs the probe and lifts once
 * the page answers ([painted]) or the backstop fires, whichever is first, and only if
 * nothing has asked for the cover since: [hold] voids every lift in flight, so a retry
 * that raised the cover again is never uncovered by the load before it.
 */
class CoverGate(
    private val scheduler: Scheduler,
    private val backstopMs: Long,
    private val probe: (generation: Int) -> Boolean,
    private val lift: (why: String) -> Unit,
) {
    private var generation = 0
    private var finished = true
    private var backstop: Scheduler.Pending? = null

    /** Why the gate last lifted, for a log or a test to read. */
    var lastLift: String? = null
        private set

    /** Whether the page under the cover has rendered since the last hold. */
    var rendered = false
        private set

    /** A load started: void any lift still on its way. */
    fun hold() {
        generation += 1
        finished = true
        rendered = false
        backstop?.cancel()
        backstop = null
    }

    /** The load finished: lift once the page has painted, or at the backstop. */
    fun loaded() {
        generation += 1
        val mine = generation
        finished = false
        rendered = false
        backstop?.cancel()
        backstop = scheduler.schedule(backstopMs) { finish(mine, "backstop") }
        if (!probe(mine)) finish(mine, "no-probe")
    }

    /** The page answered the probe for [forGeneration]. */
    fun painted(forGeneration: Int, how: String = "rendered") = finish(forGeneration, how)

    private fun finish(mine: Int, why: String) {
        if (mine != generation || finished) return
        finished = true
        backstop?.cancel()
        backstop = null
        rendered = true
        lastLift = why
        lift(why)
    }
}
