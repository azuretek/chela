package com.azuretek.claw.android

import android.content.res.AssetManager
import kotlin.math.exp
import kotlin.math.roundToInt
import org.json.JSONObject

/**
 * The loading bar's curve, ported from core/progress.js, with its milestones, floors and
 * easing read from core/spec/progress.json.
 *
 * The bar is pinned to what has really happened, a floor per milestone (start,
 * navigated, dom, done), and between two milestones it creeps toward the next floor on
 * an exponential ease, so a slow load still reads as moving and never claims to be done
 * before it is. A failed load holds its floor.
 *
 * ProgressParityTest holds this to core/fixtures/progress.json, the golden pairs
 * core/test/fixtures.test.js and ProgressParityTests.swift assert.
 */
class Progress(spec: JSONObject) {
    companion object {
        const val SPEC = "spec/progress.json"

        fun bundled(assets: AssetManager): Progress = Progress(JSONObject(BundledSpec.text(assets, SPEC)))
    }

    val order: List<String> = spec.getJSONArray("order").let { o -> (0 until o.length()).map { o.getString(it) } }
    val floor: Map<String, Int> = spec.getJSONObject("floor").let { f -> f.keys().asSequence().associateWith { f.getInt(it) } }
    private val tauMs: Double = spec.getDouble("tauMs")
    private val creep: Double = spec.getDouble("creep")

    val start: String get() = order.first()
    val done: String get() = order.last()

    /** The bar's percentage, [sinceMs] after [milestone] was reached. */
    fun percent(milestone: String = start, sinceMs: Double = 0.0, failed: Boolean = false): Int {
        val index = order.indexOf(milestone).takeIf { it >= 0 } ?: 0
        val stage = order[index]
        val floorValue = floor[stage] ?: 0
        if (stage == done) return 100
        if (failed) return floorValue
        val ceiling = floor[order[index + 1]] ?: 100
        val band = (ceiling - floorValue) * creep
        val eased = 1 - exp(-maxOf(0.0, sinceMs) / tauMs)
        return (floorValue + band * eased).roundToJs().coerceIn(0, 99)
    }

    /** Whether [next] is further along than [current], so a late report never moves the bar back. */
    fun isAhead(next: String, current: String): Boolean = order.indexOf(next) > order.indexOf(current)

    /** Math.round's rounding, half toward positive infinity, which Kotlin's roundToInt also does for positives. */
    private fun Double.roundToJs(): Int = kotlin.math.floor(this + 0.5).toInt()
}
