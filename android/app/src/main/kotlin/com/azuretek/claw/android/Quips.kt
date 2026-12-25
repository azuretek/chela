package com.azuretek.claw.android

import android.content.res.AssetManager
import org.json.JSONObject

/**
 * The loading screen's rotating lines, read from the bundled core/spec/quips.json.
 *
 * The shared loading page is handed its line rather than choosing one: the desktop
 * computes it in its main process (core/quips.js) and the iPhone in LoadingSurface
 * (Quips.swift), and this client computes it the same way from the same file, for
 * [LoadingCover] to push with the bar. The list and the interval are the spec's; the
 * wrap and the seeded start are quipAt and startAt in core/quips.js, which
 * QuipsParityTest holds this to.
 */
class Quips(spec: JSONObject) {
    companion object {
        const val SPEC = "spec/quips.json"

        fun bundled(assets: AssetManager): Quips = try {
            Quips(JSONObject(BundledSpec.text(assets, SPEC)))
        } catch (e: Exception) {
            Quips(JSONObject().put("rotateMs", 0))
        }
    }

    val all: List<String> = spec.optJSONArray("quips")?.let { list -> (0 until list.length()).map { list.getString(it) } } ?: emptyList()

    val rotateMs: Long = spec.optLong("rotateMs")

    /** The line at [step], starting from [offset], wrapping both ways rather than stopping. */
    fun quipAt(step: Double, offset: Int = 0): String? {
        val n = all.size
        if (n == 0) return null
        val raw = Math.floor(step).toLong() + offset
        val i = (((raw % n) + n) % n).toInt()
        return all[i]
    }

    /** Where to start, so two launches in a row do not open on the same line. */
    fun startAt(seed: Double = Math.random()): Int {
        val n = all.size
        if (n == 0) return 0
        return (Math.floor(Math.abs(seed) * n).toLong() % n).toInt()
    }

    /** The line for [nowMs] on the wall clock, as the desktop's tick computes it. */
    fun lineAt(nowMs: Long, offset: Int): String? = if (rotateMs <= 0) null else quipAt(nowMs.toDouble() / rotateMs, offset)
}
