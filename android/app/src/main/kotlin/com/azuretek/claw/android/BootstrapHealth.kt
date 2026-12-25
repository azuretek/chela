package com.azuretek.claw.android

import android.content.res.AssetManager
import org.json.JSONObject

/**
 * The crash-loop check, ported from core/bootstrap-health.js, with the threshold and the
 * stages read from core/spec/bootstrap-health.json.
 *
 * A build that dies before its own code runs cannot report anything, so the signal has
 * to survive a crash: the app writes a boot-attempt marker before it builds its screen
 * and clears it once a page has loaded ([BootMarker]), and a marker still there on the
 * next launch is a boot that never finished. N consecutive uncleared markers for the
 * same build is a crash loop, and the broken-build notice says so.
 *
 * This module only decides; it never writes. The rollback plan is ported for parity and
 * answers what this platform can do: Android refuses to install a lower version over a
 * higher one, so [rollbackPlan] is asked with canInstall false and the notice tells the
 * reader to reinstall from the release page.
 *
 * BootstrapHealthParityTest walks the cases core/test/bootstrap-health.test.js walks.
 */
class BootstrapHealth(spec: JSONObject) {
    companion object {
        const val SPEC = "spec/bootstrap-health.json"

        fun bundled(assets: AssetManager): BootstrapHealth = BootstrapHealth(JSONObject(BundledSpec.text(assets, SPEC)))
    }

    data class Marker(val version: String?, val attempts: Int, val stage: String, val at: Long) {
        fun toJson(): JSONObject = JSONObject().put("version", version ?: JSONObject.NULL).put("attempts", attempts).put("stage", stage).put("at", at)
    }

    data class Verdict(val attempts: Int, val stage: String?, val version: String?, val threshold: Int, val bad: Boolean)

    data class Banner(val message: String, val detail: String, val attempts: Int, val stage: String?)

    data class Plan(val rollBack: Boolean, val skip: String? = null, val from: String? = null, val to: String? = null)

    val defaultThreshold: Int = spec.getJSONObject("defaults").getInt("threshold")
    val stages: List<String> = spec.getJSONArray("stages").let { s -> (0 until s.length()).map { s.getString(it) } }

    /** A marker read back from storage, or null for anything that is not one (a malformed record reads as clean). */
    fun parse(raw: Any?): Marker? {
        val o = raw as? JSONObject ?: return null
        val attempts = o.opt("attempts")
        if (attempts !is Number || attempts.toDouble().isNaN() || attempts.toDouble().isInfinite()) return null
        return Marker(
            if (o.isNull("version")) null else o.optString("version", "").ifEmpty { null },
            attempts.toInt(),
            o.optString("stage", stages.first()),
            o.optLong("at", 0),
        )
    }

    private fun markerFor(marker: Marker?, version: String?): Marker? {
        if (marker == null) return null
        if (version != null && marker.version != null && marker.version != version) return null
        return marker
    }

    /** The record for a boot that is starting: one more attempt for the same build, or the first for a new one. */
    fun beginAttempt(previous: Marker?, version: String?, stage: String = stages.first(), now: Long = System.currentTimeMillis()): Marker {
        val prior = markerFor(previous, version)
        return Marker(version, (prior?.attempts ?: 0) + 1, if (stage in stages) stage else stages.first(), now)
    }

    /** The same record, further along; an unknown stage is not written. */
    fun reachedStage(marker: Marker?, stage: String): Marker? {
        if (marker == null || stage !in stages) return marker
        return marker.copy(stage = stage)
    }

    fun assess(marker: Marker?, version: String? = null, threshold: Number? = null): Verdict {
        val limit = threshold?.let { t -> if (t.toDouble() == Math.floor(t.toDouble()) && t.toDouble() > 0) t.toInt() else null } ?: defaultThreshold
        val record = markerFor(marker, version)
        val attempts = record?.attempts ?: 0
        return Verdict(attempts, record?.stage, record?.version, limit, attempts >= limit)
    }

    fun brokenBuildBanner(verdict: Verdict?, canRollback: Boolean = false): Banner? {
        if (verdict == null || !verdict.bad) return null
        val where = if (verdict.stage != null) " while it was still coming up (" + verdict.stage + ")" else ""
        val message = "This version keeps failing to start."
        val detail = if (canRollback) {
            "It failed to finish starting " + verdict.attempts + " times in a row" + where + ", so it can be rolled back to the last version that worked."
        } else {
            "It failed to finish starting " + verdict.attempts + " times in a row" + where + ". There is no earlier version to roll back to on this install, so reinstall from the release page."
        }
        return Banner(message, detail, verdict.attempts, verdict.stage)
    }

    fun rollbackPlan(
        version: String?,
        verdict: Verdict?,
        lastKnownGood: String?,
        canInstall: Boolean,
        suppression: Pair<String?, String?>? = null,
        auto: Boolean = true,
    ): Plan {
        if (verdict == null || !verdict.bad) return Plan(false, "not-bad")
        if (!canInstall) return Plan(false, "cannot-install")
        val good = lastKnownGood ?: return Plan(false, "no-good")
        if (good == version) return Plan(false, "good-is-current")
        if (auto && suppression != null && suppression.second == "broken" && suppression.first == version) return Plan(false, "already-tried")
        return Plan(true, from = version, to = good)
    }
}

/**
 * Where this app keeps its boot-attempt marker: SharedPreferences, written with commit()
 * so a crash a moment later cannot lose it.
 */
class BootMarker(context: android.content.Context, private val health: BootstrapHealth) {
    private val prefs = context.getSharedPreferences("chela.boot", android.content.Context.MODE_PRIVATE)

    fun read(): BootstrapHealth.Marker? = try {
        prefs.getString("marker", null)?.let { health.parse(JSONObject(it)) }
    } catch (e: Exception) {
        null
    }

    fun write(marker: BootstrapHealth.Marker) {
        prefs.edit().putString("marker", marker.toJson().toString()).commit()
    }

    /** The boot finished: nothing is left for the next launch to count. */
    fun clear() {
        prefs.edit().remove("marker").commit()
    }
}
