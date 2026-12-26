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
 * here never arrived. So on resume, and when any push arrives, the app asks the page to
 * call attention.withdrawals.since with the cursor stored for the gateway's origin
 * ([CatchUp.begin]); the shared script sends it on the page's own socket and posts the
 * answer over the transport, and [CatchUp.receive] cancels the notifications whose
 * thread (their Android tag) or notice tag was withdrawn, stores the cursor and asks
 * again while the page is not complete.
 *
 * The rules are plain functions over plain values, the same ones core/withdrawals.js
 * runs on the desktop, so WithdrawalsParityTest holds them against
 * core/fixtures/withdrawals.json on the JVM.
 */
object Withdrawals {
    /** One withdrawal as the rules read it: its thread and its non-empty tags. */
    data class Withdrawal(val thread: String, val tags: List<String>)

    /** One notification on screen: its id (the Android tag it is posted under), its thread and its notice tag. */
    data class Delivered(val id: String, val thread: String?, val tag: String?)

    /** What the page's script posted: a page of withdrawals, or an error. */
    sealed class Reply {
        abstract val asked: String

        data class Page(override val asked: String, val withdrawals: List<Withdrawal>, val cursor: String, val complete: Boolean) : Reply()

        data class Error(override val asked: String, val code: String?, val retry: Boolean) : Reply()
    }

    /** What one answer does: the cursor to store, the cursor to ask next, and whether the origin is asked no more. */
    data class Step(val store: String?, val again: String?, val stop: Boolean)

    /** The withdrawals half of core/spec/attention.json, which the app bundles. */
    class Spec(json: JSONObject) {
        val method: String = json.getString("method")
        val messageName: String = json.getString("messageName")
        val global: String = json.getString("global")
        val maxRounds: Int = json.getInt("maxRounds")
        val retryCodes: Set<String> = json.getJSONArray("retryCodes").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        val script: String = json.getString("script")

        /** The statement evaluated in the page to ask from [cursor] ("" is from the start). */
        fun statement(cursor: String): String = "window.$global && window.$global.since(" + JsonText.quote(cursor) + ")"

        companion object {
            fun bundled(assets: AssetManager): Spec = from(JSONObject(BundledSpec.text(assets, Attention.SPEC)))

            fun from(attention: JSONObject): Spec = Spec(attention.getJSONObject("withdrawals"))
        }
    }

    private fun string(json: JSONObject, key: String): String? = json.opt(key) as? String

    private fun withdrawal(raw: Any?): Withdrawal? {
        val json = raw as? JSONObject ?: return null
        val thread = string(json, "thread") ?: return null
        val list = json.opt("tags") as? JSONArray
        val tags = if (list == null) emptyList() else (0 until list.length()).mapNotNull { (list.opt(it) as? String)?.takeIf { t -> t.isNotEmpty() } }
        if (thread.isEmpty() && tags.isEmpty()) return null
        return Withdrawal(thread, tags)
    }

    /**
     * The script's message, read defensively because it comes from a page this app does
     * not own. A page missing its list, its cursor or its completeness is refused whole.
     */
    fun read(body: JSONObject?, retryCodes: Set<String>): Reply? {
        body ?: return null
        val asked = string(body, "asked") ?: ""
        return when (string(body, "type")) {
            "page" -> {
                val payload = body.opt("payload") as? JSONObject ?: return null
                val list = payload.opt("withdrawals") as? JSONArray ?: return null
                val cursor = string(payload, "cursor") ?: return null
                val complete = payload.opt("complete") as? Boolean ?: return null
                Reply.Page(asked, (0 until list.length()).mapNotNull { withdrawal(list.opt(it)) }, cursor, complete)
            }
            "error" -> {
                val code = string(body, "code")
                Reply.Error(asked, code, code != null && code in retryCodes)
            }
            else -> null
        }
    }

    /** The delivered notifications [withdrawals] remove: a withdrawn thread, or one of a withdrawal's tags. */
    fun withdrawn(delivered: List<Delivered>, withdrawals: List<Withdrawal>): List<String> {
        val threads = withdrawals.map { it.thread }.filter { it.isNotEmpty() }.toSet()
        val tags = withdrawals.flatMap { it.tags }.filter { it.isNotEmpty() }.toSet()
        return delivered.filter { d ->
            (!d.thread.isNullOrEmpty() && d.thread in threads) || (!d.tag.isNullOrEmpty() && d.tag in tags)
        }.map { it.id }
    }

    /** What one answer does on the [round]th call of a catch-up (0 for the first). */
    fun step(reply: Reply?, round: Int, maxRounds: Int): Step = when (reply) {
        null -> Step(null, null, false)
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

/** The last cursor per gateway origin. */
interface CursorStore {
    fun get(origin: String): String?

    fun set(origin: String, cursor: String)
}

/** The cursors in this app's preferences: opaque Gateway values, not credentials. */
class PrefsCursorStore(context: Context) : CursorStore {
    private val prefs = context.getSharedPreferences("chela.withdrawals", Context.MODE_PRIVATE)

    override fun get(origin: String): String? = prefs.getString(origin, null)

    override fun set(origin: String, cursor: String) {
        prefs.edit().putString(origin, cursor).apply()
    }
}

/**
 * One catch-up per gateway origin: [begin] asks from the stored cursor, unless the
 * origin refused the method; [receive] applies one answer and asks again while there is
 * more. An origin that refused is asked no more until the app's process next starts,
 * which [stopped] holds across sessions by default, so an older Gateway is asked once.
 */
class CatchUp(
    private val spec: Withdrawals.Spec,
    private val store: CursorStore,
    private val delivered: () -> List<Withdrawals.Delivered>,
    private val remove: (List<String>) -> Unit,
    private val ask: (origin: String, cursor: String) -> Unit,
    private val stopped: MutableSet<String> = STOPPED,
) {
    companion object {
        /** The origins that refused the method, for the life of the process. */
        val STOPPED: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    }

    private val rounds = mutableMapOf<String, Int>()

    fun begin(origin: String?): Boolean {
        if (origin.isNullOrEmpty() || origin in stopped) return false
        rounds[origin] = 0
        ask(origin, store.get(origin) ?: "")
        return true
    }

    fun receive(origin: String?, body: JSONObject?): List<String> {
        if (origin.isNullOrEmpty() || origin in stopped) return emptyList()
        val reply = Withdrawals.read(body, spec.retryCodes)
        val round = rounds[origin] ?: 0
        val next = Withdrawals.step(reply, round, spec.maxRounds)
        val removed = if (reply is Withdrawals.Reply.Page) Withdrawals.withdrawn(delivered(), reply.withdrawals) else emptyList()
        if (removed.isNotEmpty()) remove(removed)
        next.store?.let { store.set(origin, it) }
        if (next.stop) stopped.add(origin)
        next.again?.let {
            rounds[origin] = round + 1
            ask(origin, it)
        }
        return removed
    }
}
