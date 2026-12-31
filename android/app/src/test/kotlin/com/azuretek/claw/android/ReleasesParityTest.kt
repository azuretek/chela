package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The Android update check, held to the golden cases core/test/feed.test.js and the
 * iPhone's UpdateFeedParityTests read, so the three clients name the same newer build
 * from the same feed. The Android audience reads every release, as the desktop does,
 * so it is the `cases` set (not the iOS-only one) that applies here.
 */
class ReleasesParityTest {
    private val core = File("../../core")

    private fun entries(document: JSONObject): List<Releases.Entry> {
        val list = document.optJSONArray("entries") ?: return emptyList()
        return (0 until list.length()).map { i ->
            val e = list.getJSONObject(i)
            Releases.Entry(
                if (e.has("id") && !e.isNull("id")) e.optString("id") else null,
                if (e.has("title") && !e.isNull("title")) e.optString("title") else null,
            )
        }
    }

    @Test
    fun theFeedNamesTheSameNewerBuildTheOtherClientsName() {
        val cases = JSONObject(File(core, "fixtures/feed.json").readText()).getJSONArray("cases")
        assertTrue("the fixture has no cases, so this test would prove nothing", cases.length() > 0)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val document = c.getJSONObject("document")
            if (c.optBoolean("throws")) {
                try {
                    Releases.newerVersion(entries(document), c.getString("current"))
                    fail("$name: expected a refusal")
                } catch (e: IllegalArgumentException) {
                    // the surfaced fault the fixture names
                }
                continue
            }
            val expected = if (c.isNull("newer")) null else c.getString("newer")
            assertEquals(name, expected, Releases.newerVersion(entries(document), c.getString("current")))
        }
    }

    @Test
    fun twoVersionsCompareByReleaseTheWayCoreComparesThem() {
        val fixture = JSONObject(File(core, "fixtures/version.json").readText())
        val cases = fixture.getJSONArray("releaseCases")
        assertTrue(cases.length() > 0)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            assertEquals(c.getString("name"), c.getInt("compare"), Releases.compareRelease(c.getString("a"), c.getString("b")))
        }
    }

    @Test
    fun anAtomDocumentReadsAsItsEntriesNewestFirst() {
        val atom = """<?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry><id>tag:github.com,2008:Repository/1/v0.0.1-dev.9.bbbbbbbbbb</id><title>v0.0.1-dev.9.bbbbbbbbbb</title></entry>
              <entry><id>tag:github.com,2008:Repository/1/v0.0.1-dev.8.aaaaaaaaaa</id><title>v0.0.1-dev.8.aaaaaaaaaa</title></entry>
            </feed>"""
        val read = Releases.entries(atom)
        assertEquals(2, read.size)
        assertEquals("0.0.1-dev.9.bbbbbbbbbb", Releases.tagVersion(read[0]))
        assertEquals("0.0.1-dev.9.bbbbbbbbbb", Releases.newerVersion(read, "0.0.1-dev.8.aaaaaaaaaa"))
        assertTrue("a document this cannot read is no entries, not a crash", Releases.entries("<not xml").isEmpty())
        assertTrue("a DTD is refused", Releases.entries("<!DOCTYPE feed [<!ENTITY x SYSTEM \"file:///etc/hosts\">]><feed>&x;</feed>").isEmpty())
    }

    @Test
    fun theAndroidPairIsNamedFromTheSpecTheReleaseJobChecks() {
        val spec = { name: String -> File(core, "spec/" + name).readText() }
        val version = "0.0.1-dev.420.0123456789"
        val assets = Releases.assets(spec("release.json"), spec("feed.json"), spec("naming.json"), version)!!
        assertEquals("nucleo-android-" + version + ".apk", assets.apkName)
        assertEquals("nucleo-android-" + version + ".manifest.json", assets.manifestName)
        assertEquals("https://github.com/azuretek/nucleo-client/releases/download/v" + version + "/" + assets.apkName, assets.apkUrl)
        assertEquals("https://github.com/azuretek/nucleo-client/releases.atom", assets.feedUrl)
        assertNull(Releases.channelOf("1.0.1"))
        assertEquals("dev", Releases.channelOf(version))
    }
}
