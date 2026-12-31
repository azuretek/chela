package com.azuretek.claw.android

import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * What a release's manifest says about its APK (core/spec/release.json, androidManifest):
 * the version, the full commit, the file, its size, its SHA-256 and the SHA-256 of the
 * certificate that signed it. Written by scripts/release/android-artifact.mjs beside the APK.
 */
data class ApkManifest(val version: String, val commit: String, val file: String, val size: Long, val sha256: String, val signer: String) {
    companion object {
        fun parse(text: String): ApkManifest? = try {
            val json = JSONObject(text)
            val size = json.opt("size")
            ApkManifest(
                json.optString("version"), json.optString("commit"), json.optString("file"),
                // An integer and nothing else: a fraction or a string is no size.
                if (size is Int || size is Long) (size as Number).toLong() else -1,
                json.optString("sha256"), json.optString("signer"),
            )
        } catch (e: Exception) {
            null
        }
    }
}

/**
 * The checks that stand between a downloaded APK and the system installer. Pure, so each
 * is tested on the JVM with no device. The manifest rule is androidManifestProblem() in
 * core/release.js, and ApkVerifyParityTest holds this to the same cases
 * (core/fixtures/release.json, androidManifest). Android refuses an update signed by
 * another key anyway; checking first means the person is never asked to confirm an
 * install that cannot succeed.
 */
object ApkVerify {
    private val HEX64 = Regex("^[a-f0-9]{64}$")
    private val COMMIT = Regex("^[a-f0-9]{40}$")

    fun manifestProblem(manifest: ApkManifest?, version: String, apkName: String): String? {
        if (manifest == null) return "the manifest is not an object"
        if (manifest.version != version) return "the manifest names another version: " + manifest.version
        val parsed = Releases.parse(version) ?: return "the version is not one a release can carry: $version"
        if (!COMMIT.matches(manifest.commit)) return "the manifest carries no full commit"
        if (parsed.prerelease != null && !version.endsWith("." + manifest.commit.take(10))) return "the manifest's commit is not the one the version names"
        if (manifest.file != apkName) return "the manifest names an unexpected file: " + manifest.file
        if (manifest.size <= 0) return "the manifest carries no size"
        if (!HEX64.matches(manifest.sha256)) return "the manifest carries no SHA-256 digest"
        if (!HEX64.matches(manifest.signer)) return "the manifest names no signer certificate"
        return null
    }

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    /** The downloaded bytes against the manifest: the size first, then the digest, and nothing passes on a missing value. */
    fun digestProblem(manifest: ApkManifest, size: Long, sha256: String): String? {
        if (size != manifest.size) return "the download is $size bytes, but the release says ${manifest.size}"
        if (sha256.isEmpty() || !sha256.equals(manifest.sha256, ignoreCase = true)) return "the download does not match the release's SHA-256 digest"
        return null
    }

    /** The APK's signers against the installed app's and the manifest's, each a set of certificate SHA-256 digests. */
    fun signerProblem(apkSigners: Set<String>, installedSigners: Set<String>, manifestSigner: String): String? {
        if (apkSigners.isEmpty()) return "the download carries no signature"
        if (installedSigners.isEmpty()) return "this app's own signature could not be read"
        if (apkSigners != installedSigners) return "the download is signed by a different key than this app"
        if (manifestSigner.lowercase() !in apkSigners) return "the download is not signed by the key the release names"
        return null
    }
}

/** How a release is read: the public HTTPS one, or a test's own, set only by a test in its own process. */
interface ReleaseTransport {
    class Body(val stream: InputStream, val length: Long)

    fun text(url: String): String
    fun open(url: String): Body

    companion object {
        @Volatile
        var override: ReleaseTransport? = null

        fun current(): ReleaseTransport = override ?: Https
    }

    object Https : ReleaseTransport {
        private fun connect(url: String): HttpURLConnection {
            require(url.startsWith("https://")) { "only https is fetched" }
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 15000
            connection.readTimeout = 30000
            connection.instanceFollowRedirects = true
            connection.useCaches = false
            val code = connection.responseCode
            if (code !in 200..299) {
                connection.disconnect()
                throw IllegalStateException("the release answered $code")
            }
            return connection
        }

        override fun text(url: String): String {
            val connection = connect(url)
            return try {
                connection.inputStream.bufferedReader().use { it.readText() }
            } finally {
                connection.disconnect()
            }
        }

        override fun open(url: String): Body {
            val connection = connect(url)
            return Body(connection.inputStream, connection.contentLengthLong)
        }
    }
}

/**
 * Updating in the app: read the releases feed every client reads, and when it names a
 * newer build, offer it; on yes, download the release's APK, verify it against the
 * release's manifest (size, SHA-256, signer) and against this app's own signature, and
 * hand it to Android's package installer, which asks the person to confirm.
 *
 * ★ The install-unknown-apps permission is asked for only once an update has been
 * offered and accepted, never at launch: Android's "allow from this source" setting is
 * opened, with this app's reason first, only when there is a verified APK to install.
 *
 * Every state is reported through [report] as a sentence for About's status line.
 */
class ApkUpdater(
    private val context: Context,
    private val currentVersion: String,
    private val report: (String) -> Unit,
) {
    companion object {
        const val ACTION_STATUS = "com.azuretek.claw.android.UPDATE_STATUS"
        private const val PROGRESS_MS = 500L

        /** The updater the installer's answer reaches, set while the activity is alive. */
        @Volatile
        var live: ApkUpdater? = null
    }

    @Volatile private var busy = false
    @Volatile private var ready: File? = null
    @Volatile private var readyVersion: String? = null
    @Volatile private var installAfterPermission = false
    @Volatile private var declined: String? = null
    private val main = Handler(Looper.getMainLooper())

    private fun spec(path: String): String = BundledSpec.text(context.assets, path)

    private fun product(): String = Naming.product(context.assets).ifEmpty { "Núcleo" }

    /**
     * Reads the feed and, when it names a newer build, offers it. [asked] is a press of
     * About's button, which always answers; a check at launch stays quiet unless there is
     * something to offer, and does not offer again a version the person said no to.
     */
    fun check(asked: Boolean) {
        if (busy) return
        busy = true
        Thread {
            try {
                val feed = Releases.assets(spec("spec/release.json"), spec("spec/feed.json"), spec("spec/naming.json"), currentVersion)
                    ?: throw IllegalStateException("the release feed's address could not be formed")
                val newer = Releases.newerVersion(Releases.entries(ReleaseTransport.current().text(feed.feedUrl)), currentVersion)
                if (newer == null) {
                    if (asked) report("You are on the newest version, $currentVersion.")
                } else if (asked || declined != newer) {
                    report("Version $newer is available. You are on $currentVersion.")
                    main.post { offer(newer) }
                }
            } catch (e: Exception) {
                if (asked) report("The update check failed: " + (e.message ?: e.javaClass.simpleName))
            } finally {
                busy = false
            }
        }.apply { name = "apk-update-check" }.start()
    }

    private fun offer(version: String) {
        AlertDialog.Builder(context)
            .setTitle(product() + " " + version + " is available")
            .setMessage(
                "You are on $currentVersion. " + product() + " downloads the new version from its release, checks it is " +
                    "the file the release describes and is signed by the same key as this app, and then hands it to " +
                    "Android, which asks you to confirm the install.",
            )
            .setPositiveButton("Update") { _, _ -> download(version) }
            .setNegativeButton("Not now") { _, _ -> declined = version }
            .show()
    }

    /** Fetches the named release, verifies it and installs it; a second press while one runs is the same one. */
    fun download(version: String) {
        if (Releases.parse(version) == null || busy) return
        busy = true
        Thread {
            try {
                fetch(version)?.let { why -> report("Version $version was not installed: $why") }
            } catch (e: Exception) {
                report("Version $version was not installed: the download stopped (" + (e.message ?: e.javaClass.simpleName) + ")")
            } finally {
                busy = false
            }
        }.apply { name = "apk-update" }.start()
    }

    /** Null when the APK is verified and on its way to the installer, otherwise why not. */
    private fun fetch(version: String): String? {
        val assets = Releases.assets(spec("spec/release.json"), spec("spec/feed.json"), spec("spec/naming.json"), version)
            ?: return "the release's address could not be formed"
        val transport = ReleaseTransport.current()
        report("Downloading version $version…")
        val manifest = ApkManifest.parse(transport.text(assets.manifestUrl))
        ApkVerify.manifestProblem(manifest, version, assets.apkName)?.let { return it }
        manifest!!
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val part = File(dir, assets.apkName + ".part")
        val digest = MessageDigest.getInstance("SHA-256")
        var transferred = 0L
        var last = 0L
        transport.open(assets.apkUrl).stream.use { input ->
            part.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    transferred += n
                    if (transferred > manifest.size) {
                        part.delete()
                        return "the download is larger than the release says"
                    }
                    digest.update(buffer, 0, n)
                    output.write(buffer, 0, n)
                    val now = System.currentTimeMillis()
                    if (now - last >= PROGRESS_MS) {
                        last = now
                        report("Downloading version $version… " + (transferred * 100 / manifest.size) + "%")
                    }
                }
            }
        }
        ApkVerify.digestProblem(manifest, transferred, ApkVerify.hex(digest.digest()))?.let { part.delete(); return it }
        val apk = File(dir, assets.apkName)
        if (!part.renameTo(apk)) return "the download could not be kept"
        val archive = archiveInfo(apk)
        if (archive == null || archive.packageName != context.packageName) {
            apk.delete()
            return "the download is not an update to this app"
        }
        ApkVerify.signerProblem(signers(archive), signers(installedInfo()), manifest.signer)?.let { apk.delete(); return it }
        ready = apk
        readyVersion = version
        report("Version $version is downloaded and verified.")
        main.post { install() }
        return null
    }

    private val signingFlags: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES

    private fun archiveInfo(apk: File): PackageInfo? = context.packageManager.getPackageArchiveInfo(apk.path, signingFlags)

    private fun installedInfo(): PackageInfo? = try {
        context.packageManager.getPackageInfo(context.packageName, signingFlags)
    } catch (e: Exception) {
        null
    }

    private fun signers(info: PackageInfo?): Set<String> {
        if (info == null) return emptySet()
        val certificates = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing = info.signingInfo ?: return emptySet()
            if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory
        } else {
            @Suppress("DEPRECATION") info.signatures
        }
        return certificates?.map { ApkVerify.sha256(it.toByteArray()) }?.toSet() ?: emptySet()
    }

    /**
     * Hands the verified APK to the system installer. When Android does not yet let this
     * app install apps, the person is told why in the app's own words first, and the
     * install continues when they come back from the setting.
     */
    private fun install() {
        val apk = ready ?: return
        if (!apk.exists()) return
        if (!context.packageManager.canRequestPackageInstalls()) {
            explain()
            return
        }
        commit(apk)
    }

    /** The activity came back to the front: an install waiting on the permission continues if it was granted. */
    fun resumed() {
        if (!installAfterPermission) return
        installAfterPermission = false
        if (context.packageManager.canRequestPackageInstalls()) install()
        else report("Version $readyVersion is downloaded. Allow " + product() + " to install apps to finish the update.")
    }

    private fun explain() {
        val product = product()
        AlertDialog.Builder(context)
            .setTitle("Allow $product to install its update")
            .setMessage(
                "The new version is downloaded and verified. Android needs your permission once before $product can " +
                    "hand it to the installer: allow $product on the next screen, then come back.",
            )
            .setPositiveButton("Continue") { _, _ ->
                installAfterPermission = true
                try {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName)))
                } catch (e: Exception) {
                    installAfterPermission = false
                    report("The setting that allows installs could not be opened.")
                }
            }
            .setNegativeButton("Not now", null)
            .show()
    }

    private fun commit(apk: File) {
        try {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(context.packageName)
            val id = installer.createSession(params)
            installer.openSession(id).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("update.apk", 0, apk.length()).use { output ->
                        input.copyTo(output)
                        session.fsync(output)
                    }
                }
                val status = Intent(context, InstallStatusReceiver::class.java).setAction(ACTION_STATUS)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
                session.commit(PendingIntent.getBroadcast(context, id, status, flags).intentSender)
            }
        } catch (e: Exception) {
            report("Android's installer did not take the update: " + (e.message ?: e.javaClass.simpleName))
        }
    }

    /** What the installer reported: it needs the person's confirmation, it failed, or it is done. */
    fun status(intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> report("Android did not install the update: " + (intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "no reason given"))
        }
    }
}

/** The installer's answer. Not exported: only the PendingIntent this app made can reach it. */
class InstallStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ApkUpdater.ACTION_STATUS) ApkUpdater.live?.status(intent)
    }
}
