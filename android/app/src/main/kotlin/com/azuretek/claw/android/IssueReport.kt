package com.azuretek.claw.android

import android.content.Context
import android.content.res.AssetManager
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject

/**
 * The opt-out issue report, built and scrubbed in ONE place before it leaves, read from
 * core/spec/issue-report.json and ported from core/issue-report.js, as the iPhone's
 * IssueReport.swift is.
 *
 * The app holds the gateway token, pairing data and message content. A report is an
 * ALLOWLIST of named fields, never a dump, and every free-text field is scrubbed with the
 * spec's redaction rules and capped at the spec's length. The rules are compiled from the
 * bundled spec rather than restated here, so this client scrubs with the same list as the
 * desktop and the phone; IssueReportParityTest proves this port reproduces the golden
 * reports in core/fixtures/issue-report.json that the JS and the Swift reproduce too.
 */
class IssueReport(spec: JSONObject) {
    companion object {
        const val SPEC = "spec/issue-report.json"

        /** The bundled spec, or null when it cannot be read, in which case nothing is reported. */
        fun bundled(assets: AssetManager): IssueReport? = try {
            IssueReport(JSONObject(BundledSpec.text(assets, SPEC)))
        } catch (e: Exception) {
            null
        }

        private fun strings(a: JSONArray): List<String> = (0 until a.length()).map { a.getString(it) }
    }

    val allow: List<String> = strings(spec.getJSONArray("allow"))
    val freeText: List<String> = strings(spec.getJSONArray("freeText"))
    val kinds: List<String> = strings(spec.getJSONArray("kinds"))
    val maxFieldLength: Int = spec.getInt("maxFieldLength")
    val maxQueued: Int = spec.getInt("maxQueued")
    val collectorEnv: String = spec.getString("collectorEnv")

    private val listed = spec.getJSONArray("redactions")

    /**
     * The redaction rules, compiled once, in the spec's order. A rule java.util.regex cannot
     * compile is dropped here and counted by [everyRuleCompiled], so the parity test fails
     * rather than the rule being skipped in silence.
     */
    private val redactions: List<Pair<Regex, String>> = (0 until listed.length()).mapNotNull { i ->
        val rule = listed.getJSONObject(i)
        val options = if (rule.optString("flags").contains("i")) setOf(RegexOption.IGNORE_CASE) else emptySet()
        try {
            Regex(rule.getString("pattern"), options) to rule.getString("replacement")
        } catch (e: Exception) {
            null
        }
    }

    /** Whether every rule the spec lists compiled here. */
    val everyRuleCompiled: Boolean get() = redactions.size == listed.length()

    /**
     * Scrub one free-text value, then cap it. A Kotlin string counts UTF-16 units, as the JS
     * slice does, so every client cuts a value at the same place. The replacement is literal:
     * a spec replacement is text, never a group reference.
     */
    fun scrub(value: String, max: Int = maxFieldLength): String {
        var text = value
        for ((pattern, replacement) in redactions) text = pattern.replace(text, Regex.escapeReplacement(replacement))
        return if (text.length > max) text.substring(0, max) else text
    }

    /**
     * The report to send: only the allowed fields, in the allowlist's order, free text
     * scrubbed. A missing or null field is left out, and a value that is not a string is not
     * free text and passes as it is.
     */
    fun buildReport(facts: Map<String, Any?>): Map<String, Any> {
        val report = LinkedHashMap<String, Any>()
        for (field in allow) {
            val value = facts[field]
            if (value == null || value == JSONObject.NULL) continue
            report[field] = if (field in freeText && value is String) scrub(value) else value
        }
        return report
    }
}

/**
 * The Android half of the reporter: the installId, the bounded queue, the transport and the
 * crash hook. What a report may carry is [IssueReport]'s.
 *
 * The same shape as the iPhone's IssueReporter and the desktop's issue-reporter.js:
 * reporting is on unless the reader turned it off, the collector is named by the launch
 * environment (unset, which is the default, means every report waits in the queue), the
 * queue holds the spec's bound and drops the oldest, and nothing here throws into the app
 * it reports on. The queue file is read and written under one lock, because a crash
 * handler and the transport's callbacks reach it off the main thread.
 */
class IssueReporter(
    private val spec: IssueReport?,
    private val prefs: Prefs,
    private val queueFile: File,
    environment: Map<String, String>,
    private val appVersion: String,
    private val device: Device,
    private val transport: Transport,
    private val executor: Executor,
) {
    /** The settings this keeps: the reader's opt-out and the installId. */
    interface Prefs {
        fun string(key: String): String?
        fun setString(key: String, value: String)
        fun bool(key: String): Boolean?
        fun remove(key: String)
    }

    /** One POST of one report's bytes; [done] is told whether the collector took it. */
    fun interface Transport {
        fun post(url: String, body: ByteArray, done: (Boolean) -> Unit)
    }

    /** What the report says about the device: the architecture and major.minor of the OS. */
    data class Device(val arch: String, val osVersion: String)

    companion object {
        /** The preference a reader's opt-out is stored under, the desktop's config key. */
        const val ENABLED_KEY = "issueReporting"
        const val INSTALL_ID_KEY = "installId"
        const val PLATFORM = "android"
        private const val QUEUE_FILE = "issue-queue.json"

        /** The reporter the app runs, once [start] has made it. */
        @Volatile
        var live: IssueReporter? = null
            private set

        /**
         * Make the app's reporter, catch an uncaught exception as a report, and send what
         * earlier runs queued. Once per process: an activity made again keeps the reporter.
         *
         * The collector comes from the process environment, as on the other clients, and in
         * a debug build also from the launch intent's extra of the same name, which is how
         * a test run on a device names one. A release build ignores the extra, because any
         * app can launch this one with extras and would otherwise choose where its reports go.
         */
        fun start(context: Context, launch: android.content.Intent?, appVersion: String, product: String): IssueReporter? {
            live?.let { return it }
            val spec = IssueReport.bundled(context.assets) ?: return null
            val environment = HashMap(System.getenv())
            if (BuildConfig.DEBUG) launch?.getStringExtra(spec.collectorEnv)?.let { environment[spec.collectorEnv] = it }
            val app = context.applicationContext
            val reporter = IssueReporter(
                spec,
                SharedPrefs(app.getSharedPreferences("chela.issues", Context.MODE_PRIVATE)),
                File(app.filesDir, QUEUE_FILE),
                environment,
                appVersion,
                Device(arch(android.os.Build.SUPPORTED_ABIS?.firstOrNull()), osVersion(android.os.Build.VERSION.RELEASE)),
                HttpTransport(product),
                Executors.newSingleThreadExecutor(),
            )
            live = reporter
            reporter.install()
            return reporter
        }

        /** The build's channel, read from its version as core/updates.js's channelOf reads it. */
        fun channel(version: String): String =
            Regex("^\\d+\\.\\d+\\.\\d+-([0-9A-Za-z-]+)").find(version)?.groupValues?.get(1) ?: "stable"

        /** major.minor only, so the OS build does not narrow the device down. */
        fun osVersion(release: String?): String =
            release.orEmpty().split('.').take(2).joinToString(".").ifEmpty { "unknown" }

        /** The ABI in the names the desktop reports its arch by. */
        fun arch(abi: String?): String = when (abi) {
            "arm64-v8a" -> "arm64"
            "armeabi-v7a", "armeabi" -> "arm"
            "x86_64" -> "x64"
            "x86" -> "ia32"
            else -> "unknown"
        }

        /** The JS toISOString shape, milliseconds included, in UTC. */
        fun timestamp(at: Date): String =
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(at)

        /** One report, as the bytes that go on the wire: the keys sorted, as the phone sends them. */
        fun encode(report: Map<String, Any>): String {
            val o = JSONObject()
            for (key in report.keys.sorted()) o.put(key, report[key])
            return o.toString()
        }
    }

    private val lock = Any()

    private val collector: String? = spec?.let { environment[it.collectorEnv] }?.takeIf { it.isNotEmpty() }

    /** Whether the reader has left reporting on. Default ON (opt-out). */
    val enabled: Boolean get() = prefs.bool(ENABLED_KEY) ?: true

    /** A random id made on first use, never derived from the device or its identity, and resettable. */
    fun installId(): String {
        prefs.string(INSTALL_ID_KEY)?.takeIf { it.isNotEmpty() }?.let { return it }
        val id = UUID.randomUUID().toString().lowercase()
        prefs.setString(INSTALL_ID_KEY, id)
        return id
    }

    fun resetInstallId() = prefs.remove(INSTALL_ID_KEY)

    /** The ambient facts every report starts from, then the caller's own. */
    fun facts(kind: String, extra: Map<String, Any?> = emptyMap(), now: Date = Date()): Map<String, Any?> {
        val facts = linkedMapOf<String, Any?>(
            "reportId" to UUID.randomUUID().toString().lowercase(),
            "installId" to installId(),
            "kind" to kind,
            "appVersion" to appVersion,
            "channel" to channel(appVersion),
            "platform" to PLATFORM,
            "arch" to device.arch,
            "osVersion" to device.osVersion,
            "at" to timestamp(now),
        )
        facts.putAll(extra)
        return facts
    }

    /** Build, scrub and either send or queue one report. Never throws. */
    fun report(kind: String, extra: Map<String, Any?> = emptyMap()) {
        try {
            val spec = spec ?: return
            if (!enabled) return
            val body = encode(spec.buildReport(facts(kind, extra)))
            val target = collector ?: return enqueue(body)
            executor.execute { post(body, target) { ok -> if (!ok) enqueue(body) } }
        } catch (e: Throwable) {
            // A report that cannot be made is dropped, never thrown into the app it reports on.
        }
    }

    /**
     * The report for an exception the process is about to die of, written to the queue on
     * this thread because there is no later to send it in.
     */
    fun recordCrash(error: Throwable) {
        try {
            val spec = spec ?: return
            if (!enabled) return
            enqueue(encode(spec.buildReport(facts("uncaughtException", mapOf(
                "errorName" to error.javaClass.name,
                "errorMessage" to (error.message ?: ""),
                "stack" to error.stackTraceToString(),
            )))))
        } catch (e: Throwable) {
            // Nothing is thrown into a process that is already going down.
        }
    }

    /** Catch an uncaught exception as a report, then let the process die as it would have, and send what is queued. */
    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            recordCrash(error)
            previous?.uncaughtException(thread, error)
        }
        flush()
    }

    /** What is waiting to be sent, oldest first. */
    fun queued(): List<JSONObject> = synchronized(lock) { readQueue() }.mapNotNull {
        try { JSONObject(it) } catch (e: Exception) { null }
    }

    fun enqueue(body: String) {
        synchronized(lock) {
            val items = readQueue().toMutableList()
            items.add(body)
            val bound = maxOf(spec?.maxQueued ?: 0, 0)
            while (items.size > bound) items.removeAt(0)
            writeQueue(items)
        }
    }

    /** Send everything queued, keeping what still fails; [done] runs once every send has answered. */
    fun flush(done: () -> Unit = {}) {
        val target = collector
        if (target == null || !enabled) return done()
        executor.execute {
            val items = synchronized(lock) { readQueue() }
            if (items.isEmpty()) return@execute done()
            val failed = java.util.Collections.synchronizedList(mutableListOf<String>())
            val left = AtomicInteger(items.size)
            for (item in items) {
                post(item, target) { ok ->
                    if (!ok) failed.add(item)
                    if (left.decrementAndGet() == 0) {
                        synchronized(lock) {
                            // Whatever was queued while the flush ran stays, after what failed.
                            val added = readQueue().drop(items.size)
                            writeQueue(failed.toList() + added)
                        }
                        done()
                    }
                }
            }
        }
    }

    private fun post(body: String, collector: String, done: (Boolean) -> Unit) {
        val base = collector.removeSuffix("/")
        try {
            transport.post("$base/report", body.toByteArray(Charsets.UTF_8), done)
        } catch (e: Throwable) {
            done(false)
        }
    }

    /** The queue file: a JSON array of reports, each kept as the text it is sent as. */
    private fun readQueue(): List<String> = try {
        if (!queueFile.exists()) {
            emptyList()
        } else {
            val items = JSONArray(queueFile.readText())
            (0 until items.length()).mapNotNull { items.optJSONObject(it)?.toString() }
        }
    } catch (e: Exception) {
        emptyList()
    }

    private fun writeQueue(items: List<String>) {
        try {
            val array = JSONArray()
            for (item in items) array.put(JSONObject(item))
            queueFile.parentFile?.mkdirs()
            // Written beside the queue and renamed over it, so a crash mid-write cannot leave half a file.
            val next = File(queueFile.path + ".tmp")
            next.writeText(array.toString())
            if (!next.renameTo(queueFile)) {
                queueFile.writeText(array.toString())
                next.delete()
            }
        } catch (e: Exception) {
            // A queue that cannot be written loses reports, never the app.
        }
    }

    /** The preferences this keeps, in SharedPreferences, written with commit() so a crash a moment later cannot lose them. */
    private class SharedPrefs(private val prefs: android.content.SharedPreferences) : Prefs {
        override fun string(key: String): String? = prefs.getString(key, null)
        override fun setString(key: String, value: String) { prefs.edit().putString(key, value).commit() }
        override fun bool(key: String): Boolean? = if (prefs.contains(key)) prefs.getBoolean(key, true) else null
        override fun remove(key: String) { prefs.edit().remove(key).commit() }
    }

    /**
     * The POST, over HttpURLConnection on the reporter's own thread. No identifying header:
     * the product name is the agent, rather than the system's default, which names the OS build.
     */
    private class HttpTransport(private val agent: String) : Transport {
        override fun post(url: String, body: ByteArray, done: (Boolean) -> Unit) {
            var ok = false
            try {
                val connection = URL(url).openConnection() as HttpURLConnection
                try {
                    connection.requestMethod = "POST"
                    connection.doOutput = true
                    connection.connectTimeout = 15_000
                    connection.readTimeout = 15_000
                    connection.useCaches = false
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.setRequestProperty("User-Agent", agent)
                    connection.outputStream.use { it.write(body) }
                    ok = connection.responseCode in 200..299
                } finally {
                    connection.disconnect()
                }
            } catch (e: Exception) {
                ok = false
            }
            done(ok)
        }
    }
}
