package com.azuretek.claw.android

import android.content.res.AssetManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * The notice banner's shared facts, read from core/spec/banner.json: which controls a
 * card draws, what each says, what the X does, when the sweep is offered, and the icons.
 *
 * This client hosts the desktop's own banner and sweep pages (core/ui/banner.html and
 * sweep.html), so the cards and the pill are those files, and what this hands them is
 * [forPages], the same subset core/banner.js's forPages() hands the desktop's pages.
 * The rules a host decides by itself (whether the sweep is up, which copy an X carries)
 * are ported here from core/banner.js.
 *
 * BannerSpecParityTest holds this to the spec the desktop and the iPhone read.
 */
class BannerSpec(private val spec: JSONObject) {
    companion object {
        const val SPEC = "spec/banner.json"

        fun bundled(assets: AssetManager): BannerSpec = BannerSpec(JSONObject(BundledSpec.text(assets, SPEC)))

        /** The keys forPages() in core/banner.js hands the pages, in its order. */
        val PAGE_KEYS = listOf("card", "dismiss", "sweep", "toneIcon", "stroke", "icons")
    }

    val controls: List<String> = spec.getJSONObject("card").getJSONArray("controls").let { c -> (0 until c.length()).map { c.getString(it) } }

    /** What the banner and sweep pages are handed: the spec's page-facing half, nothing else. */
    fun forPages(): JSONObject {
        val out = JSONObject()
        for (key in PAGE_KEYS) {
            val value = spec.get(key)
            out.put(key, if (value is JSONObject) JSONObject(value.toString()) else if (value is JSONArray) JSONArray(value.toString()) else value)
        }
        return out
    }

    /** The copy a card's X carries, or null for a card that cannot be dismissed. */
    fun dismissCopy(notice: Notice): Pair<String, String>? {
        if (!notice.dismissible) return null
        val copy = spec.getJSONObject("dismiss").getJSONObject(if (notice.dismissClears) "clears" else "read")
        return copy.getString("label") to copy.getString("tooltip")
    }

    /** Whether the sweep is offered: whenever anything is unread, the cards that refuse the X included. */
    fun sweepWanted(unread: List<Notice>): Boolean = unread.isNotEmpty()

    fun toneIcon(tone: String): String? = spec.getJSONObject("toneIcon").optString(tone).takeIf { it.isNotEmpty() }
}
