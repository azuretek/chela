package com.azuretek.claw.android

import android.content.res.AssetManager
import org.json.JSONObject

/**
 * The app's half of per-session attention (issue 212), the rules
 * core/fixtures/attention.json holds for every shell.
 *
 * The Gateway decides from what the page reports whether an alert reaches this device
 * at all, and the Control UI draws the in-app banner and the New reply pill. What is
 * left to the app is its own notifications:
 *
 * - nothing is shown while the app is in front (rules 1 to 3: the page on screen is
 *   the notice, as a banner or a pill, never a system notification), and a system
 *   notification while it is not (rule 4);
 * - one notification per session thread, a new alert replacing the previous one
 *   rather than stacking (rule 5), which Android does itself for one tag and id;
 * - a session's delivered notifications are cancelled once that session is viewed,
 *   which the page reports with push.presence.set and the shared observer
 *   ([observerScript]) posts here (rules 1 and 2); a report of anything else cancels
 *   nothing (rules 3 and 4);
 * - approvals and questions are time-sensitive (rule 5), so they go on a channel of
 *   high importance, and every category has its own channel.
 *
 * The rules are plain functions over plain values, so AttentionParityTest holds them
 * against the shared cases on the JVM, and [Spec] reads the observer the iPhone
 * installs too, from the spec the APK bundles.
 */
object Attention {
    const val SPEC = "spec/attention.json"
    const val TIME_SENSITIVE = "time-sensitive"
    val BLOCKING = setOf("approval-requested", "agent-question")

    /** Android posts one notification per tag and id; the tag is the thread, and this is the id. */
    const val NOTIFICATION_ID = 212

    /** What the page reported with push.presence.set, as the observer posts it. */
    data class Report(val visible: Boolean, val sessionKey: String?, val atLatest: Boolean?) {
        companion object {
            /** The observer's payload, read defensively: it comes from a page this app does not own. */
            fun from(body: JSONObject?): Report? {
                body ?: return null
                val session = if (body.isNull("sessionKey")) null else body.opt("sessionKey") as? String
                val latest = if (body.isNull("atLatest")) null else body.opt("atLatest") as? Boolean
                return Report(body.opt("visible") == true, session?.takeIf { it.isNotEmpty() }, latest)
            }
        }
    }

    /** One notification on screen: its thread, the tag Android holds it under. */
    data class Delivered(val id: String, val thread: String)

    /** A notice's thread: the one it names, else its session, else its category. */
    fun thread(named: String?, sessionKey: String?, category: String): String =
        named?.takeIf { it.isNotEmpty() } ?: sessionKey?.takeIf { it.isNotEmpty() } ?: category

    /** By the interruption a notice names, or, from an older Gateway that names none, by its category. */
    fun timeSensitive(interruption: String?, category: String): Boolean =
        if (!interruption.isNullOrEmpty()) interruption == TIME_SENSITIVE else category in BLOCKING

    /** Whether an alert arriving now is shown as a system notification. */
    fun showsSystemNotification(appInFront: Boolean): Boolean = !appInFront

    /** The session a report shows in front, whose thread is cancelled. */
    fun viewedThread(report: Report?): String? = report?.takeIf { it.visible }?.sessionKey

    /** The delivered notifications a report cancels: the viewed session's, and only those. */
    fun cleared(delivered: List<Delivered>, report: Report?): List<String> {
        val thread = viewedThread(report) ?: return emptyList()
        return delivered.filter { it.thread == thread }.map { it.id }
    }

    /** The delivered notifications a clear notice for [thread] removes: that thread's, and only those. */
    fun cleared(delivered: List<Delivered>, thread: String): List<String> =
        delivered.filter { it.thread == thread }.map { it.id }

    /** What is left on screen after [arrivals], one notification per thread, the latest kept. */
    fun replaced(arrivals: List<Delivered>): List<String> {
        val shown = mutableListOf<Delivered>()
        for (a in arrivals) {
            shown.removeAll { it.thread == a.thread }
            shown.add(a)
        }
        return shown.map { it.id }
    }

    /** One notification channel per category; approvals and questions interrupt, the rest do not. */
    data class Channel(val id: String, val name: String, val description: String, val high: Boolean)

    val channels: List<Channel> = listOf(
        Channel("approval-requested", "Approvals", "A command waiting for you to allow or deny it.", high = true),
        Channel("agent-question", "Questions", "An agent waiting for your answer.", high = true),
        Channel("agent-finished", "Replies", "An agent finished and replied.", high = false),
        Channel("other-time-sensitive", "Other urgent alerts", "Anything else that is waiting for you.", high = true),
        Channel("other", "Other alerts", "Anything else an agent tells you about.", high = false),
    )

    /** The channel a notice goes on: its category's, else by whether it is time-sensitive. */
    fun channel(category: String, timeSensitive: Boolean): Channel =
        channels.firstOrNull { it.id == category } ?: channels.first { it.id == if (timeSensitive) "other-time-sensitive" else "other" }

    /** The shared observer and its handler name, from core/spec/attention.json. */
    class Spec(json: JSONObject) {
        val messageName: String = json.getString("messageName")
        val observerScript: String = json.getString("observerScript")
        val acceptsClear: Boolean = json.getBoolean("acceptsClear")

        companion object {
            fun bundled(assets: AssetManager): Spec = Spec(JSONObject(BundledSpec.text(assets, SPEC)))
        }
    }
}
