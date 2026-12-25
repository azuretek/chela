package com.azuretek.claw.android

import android.content.res.AssetManager
import org.json.JSONObject

/**
 * What this build may do about a new version: capability() and policy() in
 * core/updates.js, the one decision every client answers from.
 *
 * The rule is ported, as the iPhone's UpdatePolicy.swift ports it, because it is code;
 * the names it answers in are not. The four actions are read from the bundled
 * core/spec/updates.json, so a renamed action moves here with the spec, and
 * UpdatePolicyParityTest holds the port to every golden case in core/fixtures/updates.json
 * that core/test/updates.test.js and UpdatePolicyParityTests.swift assert.
 *
 * This client's own branch is "android": it installs its own update, because
 * [ApkUpdater] verifies the APK and hands it to the system installer, which asks the
 * person first; and it fetches only once the person says yes, so autoDownload is false.
 * A debug build is the source run here: it has no release to compare against, so its
 * plan does not check at launch.
 */
class UpdatePolicy(spec: JSONObject) {
    companion object {
        const val SPEC = "spec/updates.json"
        const val PLATFORM = "android"

        fun bundled(assets: AssetManager): UpdatePolicy = UpdatePolicy(JSONObject(BundledSpec.text(assets, SPEC)))
    }

    data class Capability(val action: String, val check: Boolean, val autoDownload: Boolean, val reason: String)

    data class Plan(
        val action: String,
        val check: Boolean,
        val autoDownload: Boolean,
        val reason: String,
        val canInstall: Boolean,
        val capabilityReason: String,
    )

    private val actions = spec.getJSONObject("actions")
    val install: String = actions.getString("install")
    val manual: String = actions.getString("manual")
    val notify: String = actions.getString("notify")
    val none: String = actions.getString("none")

    /** What the platform allows, ignoring the person's preference. */
    fun capability(platform: String, packaged: Boolean, macSigned: Boolean = true, appImage: Boolean = false): Capability {
        if (!packaged) return Capability(none, false, false, "running from source")
        return when (platform) {
            "win32" -> Capability(install, true, true, "NSIS updates do not require a signed build")
            "darwin" -> if (macSigned) {
                Capability(install, true, true, "signed with a Developer ID")
            } else {
                Capability(notify, true, false, "unsigned: Squirrel.Mac cannot install an update over an unsigned bundle")
            }
            "linux" -> if (appImage) {
                Capability(install, true, true, "an AppImage replaces itself in place")
            } else {
                Capability(notify, false, false, "not running as an AppImage, so there is no file an update could replace")
            }
            "ios" -> Capability(
                notify, true, false,
                "iOS does not let an app install its own update, so it can only say a release exists and offer an install link",
            )
            "android" -> Capability(
                install, true, false,
                "Android installs a verified update through its package installer once the person confirms it",
            )
            else -> Capability(notify, true, false, "no tested install path on this platform")
        }
    }

    /** The platform's answer, narrowed by the preference: off turns an install into a manual one, and never the reverse. */
    fun policy(platform: String, packaged: Boolean, macSigned: Boolean = true, appImage: Boolean = false, autoUpdate: Boolean = true): Plan {
        val base = capability(platform, packaged, macSigned, appImage)
        val canInstall = base.action == install
        if (!canInstall || autoUpdate) return Plan(base.action, base.check, base.autoDownload, base.reason, canInstall, base.reason)
        return Plan(manual, true, false, "automatic updates are turned off in Settings", canInstall, base.reason)
    }

    /** This build's plan: a release build is the packaged one. */
    fun forThisBuild(release: Boolean, autoUpdate: Boolean = true): Plan = policy(PLATFORM, packaged = release, autoUpdate = autoUpdate)
}
