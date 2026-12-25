package com.azuretek.claw.android

import android.content.res.AssetManager
import org.json.JSONObject

/** What a notice's button runs: its words and the command the host answers. */
data class NoticeAction(val label: String, val command: String)

/** One condition on the bar, as the store holds it. */
data class Notice(
    val id: String,
    val tone: String,
    val message: String,
    val detail: String?,
    val dismissible: Boolean,
    val dismissClears: Boolean,
    val progress: Double?,
    val action: NoticeAction?,
    val read: Boolean,
    val order: Int,
) {
    /** The notice as the shared banner page reads it. */
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("tone", tone)
        .put("message", message)
        .put("detail", detail ?: JSONObject.NULL)
        .put("dismissible", dismissible)
        .put("dismissClears", dismissClears)
        .put("progress", progress ?: JSONObject.NULL)
        .put("action", action?.let { JSONObject().put("label", it.label).put("command", it.command) } ?: JSONObject.NULL)
        .put("read", read)
}

/**
 * The keyed notice store, ported from create() in core/notices.js.
 *
 * A notice is a condition that stays until it is fixed, raised under an id, so raising
 * the same id replaces rather than stacks. The list is worst first by the spec's rank,
 * then oldest first within a tone, and a notice keeps the order it first had. Reading
 * takes a notice out of unread and leaves it listed; a notice that changes after being
 * read carries news and is unread again, except that a progress tick is not news. The
 * tone names and their rank are core/spec/notices.json's, read through [BundledSpec].
 *
 * NoticesParityTest holds this to core/fixtures/notices.json, the cases
 * core/test/fixtures.test.js asserts on core/notices.js and NoticesParityTests.swift on
 * the iPhone's NoticeStore.
 */
class NoticeStore(spec: JSONObject) {
    companion object {
        const val SPEC = "spec/notices.json"

        fun bundled(assets: AssetManager): NoticeStore = NoticeStore(JSONObject(BundledSpec.text(assets, SPEC)))

        /** A sentence: trimmed, capitalised, and given a full stop unless it already ends in punctuation. */
        fun sentence(text: String?): String {
            val trimmed = (text ?: "").trim()
            if (trimmed.isEmpty()) return ""
            val capitalised = trimmed.substring(0, 1).uppercase() + trimmed.substring(1)
            return if (Regex("[.!?:;]$").containsMatchIn(capitalised)) capitalised else "$capitalised."
        }
    }

    val tones: Map<String, String> = spec.getJSONObject("tones").let { t -> t.keys().asSequence().associateWith { t.getString(it) } }
    val rank: Map<String, Int> = spec.getJSONObject("rank").let { r -> r.keys().asSequence().associateWith { r.getInt(it) } }
    val error: String get() = tones.getValue("error")

    private val notices = LinkedHashMap<String, Notice>()
    private var seq = 0

    /** Told after every change, so the banner and Settings re-read. */
    var onChange: () -> Unit = {}

    private fun sameContent(a: Notice, b: Notice): Boolean =
        a.tone == b.tone && a.message == b.message && a.detail == b.detail && a.progress == b.progress && a.action == b.action

    private fun carriesNews(previous: Notice, next: Notice): Boolean {
        if (previous.tone != next.tone || previous.message != next.message || previous.action != next.action) return true
        if (previous.detail == next.detail) return false
        return previous.progress == null && next.progress == null
    }

    /** Raise or replace [id]; answers whether anything changed. [announce] makes it unread even when it did not. */
    fun set(
        id: String,
        message: String,
        tone: String = error,
        detail: String? = null,
        dismissible: Boolean = true,
        dismissClears: Boolean = false,
        action: NoticeAction? = null,
        progress: Double? = null,
        announce: Boolean = false,
    ): Boolean {
        val previous = notices[id]
        val draft = Notice(id, tone, message, detail, dismissible, dismissClears, progress, action, read = false, order = 0)
        if (previous != null && sameContent(previous, draft) && !announce) return false
        notices[id] = draft.copy(
            read = if (announce) false else previous != null && !carriesNews(previous, draft) && previous.read,
            order = previous?.order ?: seq++,
        )
        onChange()
        return true
    }

    fun markRead(id: String): Boolean {
        val notice = notices[id] ?: return false
        if (notice.read) return false
        notices[id] = notice.copy(read = true)
        onChange()
        return true
    }

    fun markAllRead(): Boolean {
        var changed = false
        for ((id, notice) in notices.entries.toList()) {
            if (notice.read) continue
            notices[id] = notice.copy(read = true)
            changed = true
        }
        if (changed) onChange()
        return changed
    }

    /** The card's X: clears a notice that says so, and reads any other. */
    fun dismiss(id: String): Boolean {
        val notice = notices[id] ?: return false
        return if (notice.dismissClears) clear(id) else markRead(id)
    }

    fun clear(id: String): Boolean {
        val gone = notices.remove(id) != null
        if (gone) onChange()
        return gone
    }

    fun get(id: String): Notice? = notices[id]

    fun list(): List<Notice> = notices.values.sortedWith(compareBy<Notice>({ rank[it.tone] ?: Int.MAX_VALUE }, { it.order }))

    fun unread(): List<Notice> = list().filter { !it.read }

    val size: Int get() = notices.size
}
