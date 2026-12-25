package com.azuretek.claw.android

import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executor
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Parity with core/issue-report.js, proven against the golden reports in
 * core/fixtures/issue-report.json that core/test/issue-report.test.js and the iPhone's
 * IssueReportParityTests reproduce too, and this client's own reporter.
 *
 * What leaves is the whole point: the app holds the gateway token, the gateway address and
 * message content, and a report is the allowlist only, with every free-text field scrubbed
 * by the spec's rules. Every client compiles the same rules from the same file, so this
 * asserts the answers rather than the regexes.
 */
class IssueReportParityTest {
    private val spec = IssueReport(JSONObject(File("../../core", "spec/issue-report.json").readText()))
    private val fixture = JSONObject(File("../../core", "fixtures/issue-report.json").readText())
    private val scratch: File = Files.createTempDirectory("issue-report-parity").toFile()

    @After
    fun cleanUp() {
        scratch.deleteRecursively()
    }

    private class MemoryPrefs : IssueReporter.Prefs {
        val values = HashMap<String, Any>()
        override fun string(key: String): String? = values[key] as? String
        override fun setString(key: String, value: String) { values[key] = value }
        override fun bool(key: String): Boolean? = values[key] as? Boolean
        override fun remove(key: String) { values.remove(key) }
    }

    private val inline = Executor { it.run() }

    private fun reporter(
        prefs: IssueReporter.Prefs,
        environment: Map<String, String> = emptyMap(),
        transport: IssueReporter.Transport = IssueReporter.Transport { _, _, _ -> fail("with no collector nothing is posted") },
    ) = IssueReporter(
        spec,
        prefs,
        File(scratch, "issue-queue.json"),
        environment,
        "1.0.1-dev.139.7d21fe49cd",
        IssueReporter.Device("arm64", "15.0"),
        transport,
        inline,
    )

    @Test
    fun everyCaseIsTheReportTheDesktopBuilds() {
        assertEquals(fixture.getInt("maxFieldLength"), spec.maxFieldLength)
        assertTrue("a redaction rule the spec lists did not compile here, so it would be skipped", spec.everyRuleCompiled)
        assertFalse("the allowlist was read from the spec", spec.allow.isEmpty())
        val scrubs = fixture.getJSONArray("scrub")
        val reports = fixture.getJSONArray("reports")
        assertTrue("expected scrub cases in core/fixtures/issue-report.json", scrubs.length() >= 10)
        assertTrue("expected report cases in core/fixtures/issue-report.json", reports.length() >= 5)
        for (i in 0 until scrubs.length()) {
            val c = scrubs.getJSONObject(i)
            assertEquals(c.getString("name"), c.getString("output"), spec.scrub(c.getString("input")))
        }
        for (i in 0 until reports.length()) {
            val c = reports.getJSONObject(i)
            val name = c.getString("name")
            val built = spec.buildReport(c.getJSONObject("facts").toMap())
            assertEquals(name, c.getJSONObject("report").toMap(), built)
            assertTrue(name + ": a field outside the allowlist", spec.allow.containsAll(built.keys))
        }
    }

    /**
     * The reporter the app runs, with no collector configured, which is the default: a
     * report waits in the bounded queue, carries the allowlist only, and a reader who turned
     * reporting off sends nothing at all.
     */
    @Test
    fun theReporterQueuesOnlyWhatTheAllowlistNames() {
        val prefs = MemoryPrefs()
        val reporter = reporter(prefs)

        val token = "gk_" + "A1b2C3d4E5f6G7h8".repeat(4)
        reporter.report("uncaughtException", mapOf(
            "errorName" to "Error",
            "errorMessage" to "connect to https://gateway.example:18789/ with $token failed",
            "gatewayUrl" to "https://gateway.example:18789/",
            "token" to token,
            "messageContent" to "the reader wrote this",
        ))
        val queued = reporter.queued()
        assertEquals("with no collector a report waits in the queue", 1, queued.size)
        val report = queued.first()
        val keys = report.keySet()
        assertTrue("a field outside the allowlist was queued: " + keys.sorted(), spec.allow.containsAll(keys))
        val blob = report.toString()
        for (leaked in listOf(token, "gateway.example", "the reader wrote this")) {
            assertFalse("the report carries $leaked", blob.contains(leaked))
        }
        assertEquals("uncaughtException", report.getString("kind"))
        assertEquals("android", report.getString("platform"))
        assertEquals(reporter.installId(), report.getString("installId"))
        assertNotNull(report.optString("at", null))

        prefs.values[IssueReporter.ENABLED_KEY] = false
        reporter.report("bootFailure", mapOf("bootAttempts" to 3))
        assertEquals("a reader who turned reporting off sends nothing", 1, reporter.queued().size)
        prefs.remove(IssueReporter.ENABLED_KEY)

        repeat(spec.maxQueued + 5) { reporter.report("rendererGone") }
        assertEquals("the queue holds the spec's bound and drops the oldest", spec.maxQueued, reporter.queued().size)
        assertEquals("the oldest report went first", "rendererGone", reporter.queued().first().getString("kind"))

        val before = reporter.installId()
        reporter.resetInstallId()
        assertNotEquals("a reset severs the thread between reports", before, reporter.installId())
    }

    /**
     * With a collector named in the environment a report is posted to its /report path, one
     * the collector refuses waits in the queue, and a flush sends what waited. A crash is
     * written straight to the queue, scrubbed like any other report.
     */
    @Test
    fun aNamedCollectorIsSentTheReportAndWhatItRefusesWaits() {
        val prefs = MemoryPrefs()
        val posted = mutableListOf<Pair<String, JSONObject>>()
        var accept = false
        val reporter = reporter(prefs, mapOf(spec.collectorEnv to "https://collector.example/"), IssueReporter.Transport { url, body, done ->
            posted.add(url to JSONObject(String(body, Charsets.UTF_8)))
            done(accept)
        })

        reporter.report("rendererGone")
        assertEquals(1, posted.size)
        assertEquals("https://collector.example/report", posted[0].first)
        assertEquals("rendererGone", posted[0].second.getString("kind"))
        assertEquals("a refused report waits in the queue", 1, reporter.queued().size)

        reporter.recordCrash(IllegalStateException("token gk_" + "A1b2C3d4E5f6G7h8".repeat(4) + " at /home/example/x"))
        val crash = reporter.queued().last()
        assertEquals("uncaughtException", crash.getString("kind"))
        assertEquals("java.lang.IllegalStateException", crash.getString("errorName"))
        assertEquals("token gk_<secret> at <path>", crash.getString("errorMessage"))
        assertFalse("the stack is scrubbed too", crash.getString("stack").contains("A1b2C3d4E5f6G7h8"))

        accept = true
        posted.clear()
        var flushed = false
        reporter.flush { flushed = true }
        assertTrue(flushed)
        assertEquals("a flush sends everything that waited", 2, posted.size)
        assertEquals("what was sent leaves the queue", 0, reporter.queued().size)
    }

    @Test
    fun theChannelAndTheDeviceAreReadTheWayTheOtherClientsReadThem() {
        assertEquals("dev", IssueReporter.channel("1.0.1-dev.139.7d21fe49cd"))
        assertEquals("stable", IssueReporter.channel("1.0.1"))
        assertEquals("15.0", IssueReporter.osVersion("15.0.2"))
        assertEquals("14", IssueReporter.osVersion("14"))
        assertEquals("arm64", IssueReporter.arch("arm64-v8a"))
        assertEquals("x64", IssueReporter.arch("x86_64"))
        assertEquals("2026-12-24T12:00:00.000Z", IssueReporter.timestamp(java.util.Date(1798113600000L)))
    }
}
