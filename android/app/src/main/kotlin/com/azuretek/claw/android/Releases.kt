package com.azuretek.claw.android

import org.json.JSONObject
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * What a release of this app is, and whether the feed names a newer one.
 *
 * The rules are core's: what a version is and how two compare (core/version.js),
 * which entry of the releases feed is the newest on this build's channel and whether
 * it is newer (core/feed.js), and what the release's Android assets are called
 * (core/spec/release.json). The names and the feed's shape are read from the bundled
 * specs; the comparison is ported, and ReleasesParityTest holds it to the golden cases
 * core/test/feed.test.js and the iPhone's UpdateFeedParityTests read, so the three
 * clients reach the same answer from the same feed.
 *
 * The Android audience reads every release, as the desktop does: every release
 * published since the APK joined the release carries it, because the release job
 * refuses to publish a release whose asset set is incomplete.
 */
object Releases {
    private val VERSION = Regex("^(\\d+)\\.(\\d+)\\.(\\d+)(?:-([0-9A-Za-z.-]+))?$")

    data class Parsed(val major: Long, val minor: Long, val patch: Long, val prerelease: String?)

    fun parse(version: String?): Parsed? {
        val m = VERSION.matchEntire((version ?: "").trim()) ?: return null
        return Parsed(
            m.groupValues[1].toLongOrNull() ?: return null,
            m.groupValues[2].toLongOrNull() ?: return null,
            m.groupValues[3].toLongOrNull() ?: return null,
            m.groupValues[4].ifEmpty { null },
        )
    }

    /** By release only, the tail dropped: the one comparison an update decision may make (core/version.js compareRelease). */
    fun compareRelease(a: String, b: String): Int {
        val left = parse(a) ?: throw IllegalArgumentException("not a version: $a")
        val right = parse(b) ?: throw IllegalArgumentException("not a version: $b")
        for ((l, r) in listOf(left.major to right.major, left.minor to right.minor, left.patch to right.patch)) {
            if (l != r) return if (l < r) -1 else 1
        }
        return 0
    }

    /**
     * By semver precedence, the build count included (core/version.js compare). Never an
     * update decision, which compareRelease owns; the update prompt's minimum is set against
     * published builds, and two dev builds of one release differ only in that count.
     */
    fun compare(a: String, b: String): Int {
        val left = parse(a) ?: throw IllegalArgumentException("not a version: $a")
        val right = parse(b) ?: throw IllegalArgumentException("not a version: $b")
        val release = compareRelease(a, b)
        if (release != 0) return release
        if (left.prerelease == right.prerelease) return 0
        val l = left.prerelease ?: return 1
        val r = right.prerelease ?: return -1
        val ls = l.split(".")
        val rs = r.split(".")
        for (i in 0 until minOf(ls.size, rs.size)) {
            val x = ls[i]
            val y = rs[i]
            val xn = x.all { it.isDigit() }
            val yn = y.all { it.isDigit() }
            val order = when {
                xn && yn -> x.toBigInteger().compareTo(y.toBigInteger())
                xn -> -1
                yn -> 1
                else -> x.compareTo(y)
            }
            if (order != 0) return if (order < 0) -1 else 1
        }
        return ls.size.compareTo(rs.size).coerceIn(-1, 1)
    }

    /** The channel a build is on, from its own version: the first prerelease identifier, or null for stable (updates.js channelOf). */
    fun channelOf(version: String?): String? =
        Regex("^\\d+\\.\\d+\\.\\d+-([0-9A-Za-z-]+)").find((version ?: "").trim())?.groupValues?.get(1)

    /** One Atom entry, as much of it as the reader needs. */
    data class Entry(val id: String?, val title: String?)

    /** The version an entry names: the last segment of its id (or its title), the leading v dropped (feed.js tagVersion). */
    fun tagVersion(entry: Entry): String? {
        val source = entry.id?.takeIf { it.isNotEmpty() } ?: entry.title ?: return null
        val tag = source.split("/").last()
        val trimmed = tag.trim().removePrefix("v")
        return trimmed.ifEmpty { null }
    }

    /** The newest version on a channel, entries newest first as GitHub serves them (feed.js newestOnChannel). */
    fun newestOnChannel(entries: List<Entry>, wantPrerelease: Boolean): String? {
        for (entry in entries) {
            val version = tagVersion(entry) ?: continue
            val parsed = parse(version) ?: continue
            if ((parsed.prerelease != null) != wantPrerelease) continue
            return version
        }
        return null
    }

    /** Whether the feed's newest is one to offer: not this very build, and not a lower release (feed.js isNewerBuild). */
    fun isNewerBuild(candidate: String, current: String): Boolean {
        if (parse(current) == null) throw IllegalArgumentException("not a version: $current")
        if (parse(candidate) == null) throw IllegalArgumentException("not a version: $candidate")
        if (candidate == current) return false
        return compareRelease(candidate, current) >= 0
    }

    /** The newer version to offer this build, or null (feed.js newerVersion). */
    fun newerVersion(entries: List<Entry>, current: String): String? {
        if (parse(current) == null) throw IllegalArgumentException("not a version: $current")
        val advertised = newestOnChannel(entries, channelOf(current) != null) ?: return null
        return if (isNewerBuild(advertised, current)) advertised else null
    }

    /** The entries of a releases.atom document, newest first, or an empty list for one this cannot read. */
    fun entries(atom: String): List<Entry> = try {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            // A remote document: no DTDs and no external entities.
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            isExpandEntityReferences = false
        }
        val doc = factory.newDocumentBuilder().parse(ByteArrayInputStream(atom.toByteArray(Charsets.UTF_8)))
        val nodes = doc.getElementsByTagNameNS("*", "entry")
        (0 until nodes.length).map { i ->
            val entry = nodes.item(i) as Element
            fun child(name: String): String? {
                val list = entry.getElementsByTagNameNS("*", name)
                return if (list.length > 0) list.item(0).textContent?.trim() else null
            }
            Entry(child("id"), child("title"))
        }
    } catch (e: Exception) {
        emptyList()
    }

    /** Where this app's release assets live, from the bundled specs. */
    data class Assets(val feedUrl: String, val apkName: String, val apkUrl: String, val manifestName: String, val manifestUrl: String, val releaseUrl: String)

    /**
     * The URLs a release's Android pair is read from, built from core/spec/release.json
     * (the names and the tag prefix), core/spec/feed.json (the feed and notes paths) and
     * core/spec/naming.json (the repository), so no name is spelled here.
     */
    fun assets(releaseSpec: String, feedSpec: String, namingSpec: String, version: String): Assets? = try {
        val release = JSONObject(releaseSpec)
        val feed = JSONObject(feedSpec)
        val repo = JSONObject(namingSpec).getJSONObject("repo")
        val base = "https://github.com/" + repo.getString("owner") + "/" + repo.getString("name") + "/"
        val tag = release.getString("tagPrefix") + version
        val names = release.getJSONObject("children").getJSONObject("android").getJSONArray("assets")
        val apk = names.getString(0).replace("{version}", version)
        val manifest = names.getString(1).replace("{version}", version)
        Assets(
            feedUrl = base + feed.getString("releasesPath"),
            apkName = apk,
            apkUrl = base + "releases/download/" + tag + "/" + apk,
            manifestName = manifest,
            manifestUrl = base + "releases/download/" + tag + "/" + manifest,
            releaseUrl = base + feed.getString("releaseNotesPath") + version,
        )
    } catch (e: Exception) {
        null
    }

    /** The releases page, for the About page's Releases link. */
    fun releasesPage(namingSpec: String): String? = try {
        val repo = JSONObject(namingSpec).getJSONObject("repo")
        "https://github.com/" + repo.getString("owner") + "/" + repo.getString("name") + "/releases"
    } catch (e: Exception) {
        null
    }
}
