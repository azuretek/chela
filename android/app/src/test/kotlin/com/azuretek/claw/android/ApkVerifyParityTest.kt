package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What stands between a downloaded APK and Android's installer, held to the cases
 * core/test/release.test.js asserts for androidManifestProblem() in core/release.js
 * (core/fixtures/release.json, androidManifest), so the pipeline that writes a
 * manifest and the phone that reads it refuse the same manifests.
 */
class ApkVerifyParityTest {
    private val core = File("../../core")

    @Test
    fun theManifestRuleRefusesWhatCoreRefuses() {
        val cases = JSONObject(File(core, "fixtures/release.json").readText()).getJSONObject("androidManifest").getJSONArray("cases")
        assertTrue("the fixture has no cases, so this test would prove nothing", cases.length() > 0)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val version = c.getString("version")
            val manifest = ApkManifest.parse(c.getJSONObject("manifest").toString())
            val problem = ApkVerify.manifestProblem(manifest, version, "nucleo-android-$version.apk")
            if (c.isNull("problem")) assertNull(name, problem) else assertNotNull("$name: expected a refusal", problem)
        }
        assertNotNull("a manifest that is not JSON is refused", ApkVerify.manifestProblem(ApkManifest.parse("not json"), "1.0.2", "nucleo-android-1.0.2.apk"))
    }

    @Test
    fun aDownloadMustBeTheBytesTheManifestDescribes() {
        val bytes = "an apk".toByteArray()
        val manifest = ApkManifest("1.0.2", "a".repeat(40), "nucleo-android-1.0.2.apk", bytes.size.toLong(), ApkVerify.sha256(bytes), "b".repeat(64))
        assertNull(ApkVerify.digestProblem(manifest, bytes.size.toLong(), ApkVerify.sha256(bytes)))
        assertNotNull("a short download is refused", ApkVerify.digestProblem(manifest, bytes.size - 1L, ApkVerify.sha256(bytes)))
        assertNotNull("other bytes are refused", ApkVerify.digestProblem(manifest, bytes.size.toLong(), ApkVerify.sha256("other".toByteArray())))
        assertNotNull("no digest is refused", ApkVerify.digestProblem(manifest, bytes.size.toLong(), ""))
    }

    @Test
    fun aDownloadMustBeSignedByThisAppsKeyAndTheReleasesKey() {
        val ours = setOf("b".repeat(64))
        assertNull(ApkVerify.signerProblem(ours, ours, "B".repeat(64)))
        assertNotNull("another key than this app's is refused", ApkVerify.signerProblem(setOf("c".repeat(64)), ours, "c".repeat(64)))
        assertNotNull("a key the release does not name is refused", ApkVerify.signerProblem(ours, ours, "c".repeat(64)))
        assertNotNull("an unsigned download is refused", ApkVerify.signerProblem(emptySet(), ours, "b".repeat(64)))
        assertNotNull("an unreadable own signature is refused", ApkVerify.signerProblem(ours, emptySet(), "b".repeat(64)))
        assertEquals(64, ApkVerify.sha256(ByteArray(0)).length)
    }
}
