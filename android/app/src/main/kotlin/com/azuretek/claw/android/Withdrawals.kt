package com.azuretek.claw.android

import android.content.Context
import android.content.res.AssetManager
import android.os.Handler
import android.os.Looper
import java.lang.ref.WeakReference
import java.util.Collections
import org.json.JSONArray
import org.json.JSONObject

/**
 * Catching up on withdrawn notifications (core/spec/attention.json, withdrawals): the
 * Gateway withdrew a notification and the data message that would have cancelled it
 * here never arrived. So on resume, on a gateway page load, when the page's socket
 * connects or the page becomes visible, and when any push arrives, the app asks the page
 * to call attention.withdrawals.since with the cursor stored for the gateway's origin
 * ([CatchUp.begin]), one call in flight at a time with one rerun queued; the shared
 * script sends it on the page's own socket and posts the answer over the transport, and
 * [CatchUp.receive] cancels the notifications whose thread (their Android tag) or notice
 * tag was withdrawn and that the Gateway sent no later than the withdrawal, stores the
 * cursor and asks again while the page is not complete.
 *
 * The rules are plain functions over plain values, the same ones core/withdrawals.js
 * runs on the desktop, so WithdrawalsParityTest holds them against
 * core/fixtures/withdrawals.json on the JVM.
 */
object Withdrawals {
    /** One withdrawal as the rules read it: its thread, its non-empty tags and the Gateway's time of it (null when it sent none). */
    data class Withdrawal(val thread: String, val tags: List<String>, val at: Double? = null)

    /**
     * One notification on screen: its id (the Android tag it is posted under), its thread,
     * its notice tag and the Gateway's time it was sent (null for one posted before this
     * build kept it).
     */
    data class Delivered(val id: String, val thread: String?, val tag: String?, val at: Double? = null)

    /** A stored cursor and the signed-in who it was issued for ("" for none). */
    data class Mark(val cursor: String, val who: String)

    /** What the page's script posted: a page of withdrawals, an error, or one of the page's own triggers. */
    sealed class Reply {
        data class Page(val asked: String, val who: String, val withdrawals: List<Withdrawal>, val cursor: String, val complete: Boolean) : Reply()

        data class Error(val asked: String, val who: String, val code: String?, val retry: Boolean) : Reply()

        /** `connected` (the page's socket was answered ok) or `visible`. */
        data class Trigger(val kind: String) : Reply()
    }

    /** What one answer does: the cursor to store, the cursor to ask next, and whether the origin is asked no more. */
    data class Step(val store: String?, val again: String?, val stop: Boolean)

    /** The withdrawals half of core/spec/attention.json, which the app bundles. */
    class Spec(json: JSONObject) {
        val method: String = json.getString("method")
        val messageName: String = json.getString("messageName")
        val global: String = json.getString("global")
        val maxRounds: Int = json.getInt("maxRounds")
        val flightMs: Long = json.getLong("flightMs")
        val retryCodes: Set<String> = json.getJSONArray("retryCodes").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        val script: String = json.getString("script")

        /** The statement evaluated in the page to ask from [cursor] ("" is from the start), naming [who] the cursor was issued for. */
        fun statement(cursor: String, who: String): String =
            "window.$global && window.$global.since(" + JsonText.quote(cursor) + ", " + JsonText.quote(who) + ")"

        companion object {
            fun bundled(assets: AssetManager): Spec = from(JSONObject(BundledSpec.text(assets, Attention.SPEC)))

            fun from(attention: JSONObject): Spec = Spec(attention.getJSONObject("withdrawals"))
        }
    }

    private fun string(json: JSONObject, key: String): String? = json.opt(key) as? String

    /** A Gateway time: a JSON number of milliseconds, and not a boolean or a string. */
    fun time(value: Any?): Double? = (value as? Number)?.toDouble()?.takeIf { it.isFinite() }

    private fun withdrawal(raw: Any?): Withdrawal? {
        val json = raw as? JSONObject ?: return null
        val thread = string(json, "thread") ?: return null
        val list = json.opt("tags") as? JSONArray
        val tags = if (list == null) emptyList() else (0 until list.length()).mapNotNull { (list.opt(it) as? String)?.takeIf { t -> t.isNotEmpty() } }
        if (thread.isEmpty() && tags.isEmpty()) return null
        return Withdrawal(thread, tags, time(json.opt("at")))
    }

    /**
     * The script's message, read defensively because it comes from a page this app does
     * not own. A page missing its list, its cursor or its completeness is refused whole.
     */
    fun read(body: JSONObject?, retryCodes: Set<String>): Reply? {
        body ?: return null
        val asked = string(body, "asked") ?: ""
        val who = string(body, "who") ?: ""
        return when (string(body, "type")) {
            "page" -> {
                val payload = body.opt("payload") as? JSONObject ?: return null
                val list = payload.opt("withdrawals") as? JSONArray ?: return null
                val cursor = string(payload, "cursor") ?: return null
                val complete = payload.opt("complete") as? Boolean ?: return null
                Reply.Page(asked, who, (0 until list.length()).mapNotNull { withdrawal(list.opt(it)) }, cursor, complete)
            }
            "error" -> {
                val code = string(body, "code")
                Reply.Error(asked, who, code, code != null && code in retryCodes)
            }
            "connected", "visible" -> Reply.Trigger(string(body, "type") ?: "")
            else -> null
        }
    }

    /**
     * Whether a notification sent at [shown] was sent no later than a withdrawal at [at],
     * both Gateway times: one without a time counts as earlier, and a withdrawal without
     * one bounds nothing. The device's clock (a notification's postTime) is never read,
     * so its skew cannot remove a newer alert.
     */
    fun notLater(shown: Double?, at: Double?): Boolean = shown == null || at == null || shown <= at

    /** The delivered notifications [withdrawals] remove: a withdrawal names its thread or its tag, and it was sent no later than that withdrawal. */
    fun withdrawn(delivered: List<Delivered>, withdrawals: List<Withdrawal>): List<String> =
        delivered.filter { d ->
            withdrawals.any { w ->
                val thread = !d.thread.isNullOrEmpty() && d.thread == w.thread
                val tag = !d.tag.isNullOrEmpty() && d.tag in w.tags
                (thread || tag) && notLater(d.at, w.at)
            }
        }.map { it.id }

    /** What one answer does on the [round]th call of a catch-up (0 for the first). */
    fun step(reply: Reply?, round: Int, maxRounds: Int): Step = when (reply) {
        null, is Reply.Trigger -> Step(null, null, false)
        is Reply.Error -> Step(null, null, !reply.retry)
        is Reply.Page -> {
            val moved = reply.cursor.isNotEmpty() && reply.cursor != reply.asked
            Step(reply.cursor, if (!reply.complete && moved && round + 1 < maxRounds) reply.cursor else null, false)
        }
    }
}

/**
 * The live gateway session, for a push that arrives on Firebase's thread: any push is a
 * trigger to catch up (core/spec/attention.json, withdrawals), run on the main thread
 * because the page is a web view.
 */
object WithdrawalsTrigger {
    @Volatile private var session: WeakReference<GatewaySession>? = null

    fun hold(live: GatewaySession) {
        session = WeakReference(live)
    }

    fun release(live: GatewaySession) {
        if (session?.get() === live) session = null
    }

    fun fire() {
        Handler(Looper.getMainLooper()).post { session?.get()?.catchUpWithdrawals() }
    }
}

/** The last cursor per gateway origin, and who it was issued for. */
interface CursorStore {
    fun get(origin: String): Withdrawals.Mark?

    fun set(origin: String, mark: Withdrawals.Mark)

    fun clear(origin: String)
}

/**
 * The cursors in this app's preferences: opaque Gateway values, not credentials. One
 * entry per gateway origin, `{ cursor, who }` under `mark:<origin>`; a bare cursor an
 * earlier build kept under the origin itself is read as issued to no one and replaced on
 * the next store.
 */
class PrefsCursorStore(context: Context) : CursorStore {
    private val prefs = context.getSharedPreferences("chela.withdrawals", Context.MODE_PRIVATE)

    override fun get(origin: String): Withdrawals.Mark? {
        prefs.getString(MARK + origin, null)?.let { text ->
            val json = try { JSONObject(text) } catch (e: Exception) { null }
            val cursor = json?.opt("cursor") as? String
            if (json != null && cursor != null) return Withdrawals.Mark(cursor, json.opt("who") as? String ?: "")
        }
        return prefs.getString(origin, null)?.let { Withdrawals.Mark(it, "") }
    }

    override fun set(origin: String, mark: Withdrawals.Mark) {
        prefs.edit().putString(MARK + origin, JSONObject().put("cursor", mark.cursor).put("who", mark.who).toString()).remove(origin).apply()
    }

    override fun clear(origin: String) {
        prefs.edit().remove(MARK + origin).remove(origin).apply()
    }

    private companion object {
        const val MARK = "mark:"
    }
}

/**
 * One catch-up per gateway origin: [begin] asks from the stored cursor, unless the
 * origin refused the method or a call is in flight, in which case one rerun is queued
 * for when it ends (a call in flight longer than flightMs, or one the page's reconnect
 * replaced, is counted lost); [receive] applies one answer, stores its cursor once the
 * page is applied, and asks again while there is more. An answer for another signed-in
 * profile than the stored cursor's replaces that cursor, or clears it. An origin that
 * refused is asked no more until the app's process next starts, which [stopped] holds
 * across sessions by default, so an older Gateway is asked once.
 */
class CatchUp(
    private val spec: Withdrawals.Spec,
    private val store: CursorStore,
    private val delivered: () -> List<Withdrawals.Delivered>,
    private val remove: (List<String>) -> Unit,
    private val ask: (origin: String, cursor: String, who: String) -> Unit,
    private val stopped: MutableSet<String> = STOPPED,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    companion object {
        /** The origins that refused the method, for the life of the process. */
        val STOPPED: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    }

    private class Flight(val round: Int, val since: Long, var queued: Boolean)

    private val flights = mutableMapOf<String, Flight>()

    /** Whether a call is in flight for [origin]. */
    fun inFlight(origin: String): Boolean = origin in flights

    private fun start(origin: String) {
        val mark = store.get(origin)
        flights[origin] = Flight(0, now(), false)
        ask(origin, mark?.cursor ?: "", mark?.who ?: "")
    }

    fun begin(origin: String?): Boolean {
        if (origin.isNullOrEmpty() || origin in stopped) return false
        val flight = flights[origin]
        if (flight != null && now() - flight.since < spec.flightMs) {
            flight.queued = true
            return false
        }
        start(origin)
        return true
    }

    fun receive(origin: String?, body: JSONObject?): List<String> {
        if (origin.isNullOrEmpty() || origin in stopped) return emptyList()
        val reply = Withdrawals.read(body, spec.retryCodes) ?: return emptyList()
        if (reply is Withdrawals.Reply.Trigger) {
            // A socket that just connected has nothing in flight: whatever was is lost or re-sent.
            if (reply.kind == "connected") flights.remove(origin)
            begin(origin)
            return emptyList()
        }
        val flight = flights[origin]
        val round = flight?.round ?: 0
        val next = Withdrawals.step(reply, round, spec.maxRounds)
        val who = when (reply) {
            is Withdrawals.Reply.Page -> reply.who
            is Withdrawals.Reply.Error -> reply.who
            is Withdrawals.Reply.Trigger -> ""
        }
        val removed = if (reply is Withdrawals.Reply.Page) Withdrawals.withdrawn(delivered(), reply.withdrawals) else emptyList()
        if (removed.isNotEmpty()) remove(removed)
        val cursor = next.store
        if (cursor != null) {
            store.set(origin, Withdrawals.Mark(cursor, who))
        } else if (store.get(origin)?.let { it.who != who } == true) {
            store.clear(origin)
        }
        val again = next.again
        when {
            next.stop -> {
                stopped.add(origin)
                flights.remove(origin)
            }
            again != null -> {
                flights[origin] = Flight(round + 1, now(), flight?.queued ?: false)
                ask(origin, again, who)
            }
            else -> {
                flights.remove(origin)
                if (flight?.queued == true) start(origin)
            }
        }
        return removed
    }
}
