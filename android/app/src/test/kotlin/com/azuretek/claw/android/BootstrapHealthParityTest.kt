package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The crash-loop check against core/spec/bootstrap-health.json, walking the cases
 * core/test/bootstrap-health.test.js walks on core/bootstrap-health.js.
 */
class BootstrapHealthParityTest {
    private val spec = JSONObject(File("../../core", "spec/bootstrap-health.json").readText())
    private val health = BootstrapHealth(spec)
    private val v = "1.0.1-dev.139.7d21fe49cd"
    private val other = "1.0.0-dev.100.aaaaaaaaaa"
    private val bad = BootstrapHealth.Verdict(3, "gateway-connect", null, 3, true)

    @Test
    fun aFirstBootOfABuildStartsTheCountAtOne() {
        val marker = health.beginAttempt(null, v)
        assertEquals(1, marker.attempts)
        assertEquals(v, marker.version)
        assertEquals(health.stages.first(), marker.stage)
    }

    @Test
    fun theDefaultThresholdIsALoopAndNotAnAccident() {
        assertEquals(spec.getJSONObject("defaults").getInt("threshold"), health.defaultThreshold)
        var marker = health.beginAttempt(null, v)
        assertFalse(health.assess(marker, v).bad)
        marker = health.beginAttempt(marker, v)
        assertFalse(health.assess(marker, v).bad)
        marker = health.beginAttempt(marker, v)
        assertTrue(health.assess(marker, v).bad)
        assertEquals(3, marker.attempts)
        assertFalse("a healthy build is never bad", health.assess(null, v).bad)
    }

    @Test
    fun theThresholdIsTheCallersAndABadOneFallsBackToTheDefault() {
        val marker = health.beginAttempt(health.beginAttempt(null, v), v)
        assertTrue(health.assess(marker, v, 2).bad)
        for (t in listOf<Number>(0, -5, 2.5)) assertEquals(health.defaultThreshold, health.assess(marker, v, t).threshold)
    }

    @Test
    fun theCountIsScopedToTheBuild() {
        var marker = health.beginAttempt(null, other)
        marker = health.beginAttempt(marker, other)
        marker = health.beginAttempt(marker, other)
        assertTrue(health.assess(marker, other).bad)
        assertEquals(0, health.assess(marker, v).attempts)
        assertEquals(1, health.beginAttempt(marker, v).attempts)
    }

    @Test
    fun theStageTravelsOnTheMarkerButNeverMovesTheCount() {
        var marker = health.reachedStage(health.beginAttempt(null, v), "gateway-connect")!!
        assertEquals("gateway-connect", marker.stage)
        assertEquals(1, marker.attempts)
        marker = health.reachedStage(marker, "not-a-stage")!!
        assertEquals("gateway-connect", marker.stage)
        assertEquals("gateway-connect", health.assess(marker, v).stage)
    }

    @Test
    fun aMalformedMarkerReadsAsNoCrash() {
        for (junk in listOf(null, JSONObject(), JSONObject().put("attempts", "three"), JSONObject().put("attempts", Double.NaN.toString()), 42, "nope")) {
            val verdict = health.assess(health.parse(junk), v)
            assertEquals(junk.toString(), 0, verdict.attempts)
            assertFalse(verdict.bad)
        }
        val stored = health.beginAttempt(null, v).toJson()
        assertEquals(1, health.parse(JSONObject(stored.toString()))!!.attempts)
    }

    @Test
    fun theBannerNamesTheCountAndOffersARollbackOnlyWhereOneIsPossible() {
        assertNull(health.brokenBuildBanner(health.assess(null, v)))
        assertNull(health.brokenBuildBanner(null))
        val with = health.brokenBuildBanner(bad, canRollback = true)!!
        assertTrue(with.message.contains("keeps failing to start"))
        assertTrue(with.detail.contains("3 times in a row"))
        assertTrue(with.detail.contains("gateway-connect"))
        assertTrue(with.detail.contains("rolled back"))
        val without = health.brokenBuildBanner(bad, canRollback = false)!!
        assertTrue(without.detail.contains("reinstall from the release page"))
        assertFalse(without.detail.contains("can be rolled back"))
        val noStage = health.brokenBuildBanner(bad.copy(stage = null), canRollback = true)!!
        assertFalse(noStage.detail.contains("coming up ("))
    }

    @Test
    fun aCrashLoopingBuildWithAPinnedGoodOnAnInstallablePlatformRollsBack() {
        val plan = health.rollbackPlan(v, bad, other, canInstall = true)
        assertTrue(plan.rollBack)
        assertEquals(v, plan.from)
        assertEquals(other, plan.to)
        assertEquals("not-bad", health.rollbackPlan(v, health.assess(null, v), other, canInstall = true).skip)
        assertEquals("this platform", "cannot-install", health.rollbackPlan(v, bad, other, canInstall = false).skip)
        assertEquals("no-good", health.rollbackPlan(v, bad, null, canInstall = true).skip)
        assertEquals("good-is-current", health.rollbackPlan(v, bad, v, canInstall = true).skip)
        assertEquals("already-tried", health.rollbackPlan(v, bad, other, canInstall = true, suppression = v to "broken").skip)
        assertTrue(health.rollbackPlan(v, bad, other, canInstall = true, suppression = v to "broken", auto = false).rollBack)
        assertTrue(health.rollbackPlan(v, bad, other, canInstall = true, suppression = v to "stalled").rollBack)
        assertNotNull(health.rollbackPlan(v, bad, other, canInstall = true, suppression = other to "broken").to)
    }
}
