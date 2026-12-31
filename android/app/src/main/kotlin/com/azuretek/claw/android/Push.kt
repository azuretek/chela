package com.azuretek.claw.android

import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONObject

/**
 * Attention notifications while the app is not in front: an approval waiting, an
 * agent's question, or an agent's reply (issue 205). The Android half of what the
 * iPhone does in mobile/Nucleo/Push.swift, through the same push relay.
 *
 * The device gets a Firebase push token and makes a 32-byte key once, kept in the
 * Keystore-backed [SecureStore]; the Control UI hands both to the gateway for this
 * paired device with `push.native.register` (platform `android`) once it connects,
 * through `window.openclawShell.pushRegistration` ([PushBridge]). The gateway seals
 * each notice with the key, so the relay and Firebase carry only bytes they cannot
 * read, and [PushService] opens them.
 *
 * Firebase is configured from build settings rather than a google-services.json in the
 * tree: the release writes that file from the CHELA_GOOGLE_SERVICES_JSON secret and
 * Gradle turns its four values into BuildConfig fields (app/build.gradle.kts). A build
 * without it runs without push, and Settings says so.
 *
 * What Settings, Notifications reports ([PushStatus]) is recorded here as the push
 * path learns it, so the row reads the path itself rather than a copy of its rules.
 */
object Push {
    /** Where the key is kept, in the shell's Keystore-backed store. */
    const val KEY_ACCOUNT = "push.key"
    private const val PREFS = "chela.push"
    private const val ASKED = "notifications.asked"

    @Volatile private var ready = false

    /** Whether this build carries a Firebase configuration at all. */
    val available: Boolean
        get() = BuildConfig.FIREBASE_APP_ID.isNotEmpty() && BuildConfig.FIREBASE_API_KEY.isNotEmpty()

    // The facts the Settings row is derived from, recorded where the push path learns them.
    @Volatile var token: String? = null
        private set
    @Volatile var keyUnavailable = false
        private set
    private val awaitingAnswer = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val outcomes = java.util.concurrent.ConcurrentHashMap<String, PushStatus.Outcome>()

    /** Raised whenever one of the facts above changes, so Settings re-reads its row. */
    @Volatile var changed: () -> Unit = {}

    fun configure(context: Context): Boolean {
        if (ready) return true
        if (!available) return false
        synchronized(this) {
            if (ready) return true
            if (FirebaseApp.getApps(context).isEmpty()) {
                val options = FirebaseOptions.Builder()
                    .setApplicationId(BuildConfig.FIREBASE_APP_ID)
                    .setApiKey(BuildConfig.FIREBASE_API_KEY)
                    .setProjectId(BuildConfig.FIREBASE_PROJECT_ID)
                    .setGcmSenderId(BuildConfig.FIREBASE_SENDER_ID)
                    .build()
                FirebaseApp.initializeApp(context.applicationContext, options)
            }
            ready = true
        }
        return true
    }

    /** Whether Android lets this app post notifications: the runtime permission from Android 13, and the app's own switch. */
    fun notificationsAllowed(context: Context): Boolean {
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        return granted && (manager?.areNotificationsEnabled() ?: true)
    }

    /** What Android answered, reduced to what the row needs: allowed, refused, or not asked yet. */
    fun authorization(context: Context): PushStatus.Authorization = when {
        notificationsAllowed(context) -> PushStatus.Authorization.ALLOWED
        asked(context) || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> PushStatus.Authorization.DENIED
        else -> PushStatus.Authorization.NOT_ASKED
    }

    fun asked(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ASKED, false)

    fun markAsked(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(ASKED, true).apply()
    }

    /**
     * What the page registers with the gateway ([registrationBody]), or null where push
     * cannot work here: no Firebase settings in this build, notifications not allowed,
     * no token within the wait, or no key. Blocks, so it runs off the UI thread.
     */
    fun registration(context: Context, store: SecureStore, acceptsClear: Boolean, client: JSONObject, waitSeconds: Long = 15): JSONObject? {
        if (!configure(context)) return null
        if (!notificationsAllowed(context)) return null
        val done = CountDownLatch(1)
        var fetched: String? = null
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            if (task.isSuccessful) fetched = task.result
            done.countDown()
        }
        if (!done.await(waitSeconds, TimeUnit.SECONDS)) return null
        val value = fetched?.takeIf { it.isNotEmpty() } ?: return null
        receive(value)
        val key = key(store)
        if (keyUnavailable != (key == null)) {
            keyUnavailable = key == null
            changed()
        }
        key ?: return null
        return registrationBody(value, key, acceptsClear, client)
    }

    /**
     * The registration itself, `{ token, platform, key, accepts?, client }`, by one rule
     * with the iPhone's (core/fixtures/push-registration.json). It names the notices
     * beyond alerts this device handles (`accepts`) when the spec's acceptsClear is on
     * (the page drops it, so the shared observer adds it to the page's own registration
     * frame), and the app (`client`, [ClientIdentity.registrationClient]), which a
     * Control UI that reads it forwards for the gateway's Devices list and an older one
     * drops, so a gateway that does not know the field registers this phone as before.
     */
    fun registrationBody(token: String, key: String, acceptsClear: Boolean, client: JSONObject): JSONObject {
        val registration = JSONObject().put("token", token).put("platform", "android").put("key", key)
        if (acceptsClear) registration.put("accepts", JSONArray().put("clear"))
        return registration.put("client", client)
    }

    /** A token from Firebase, by the registration or by a refresh. */
    fun receive(value: String?) {
        if (value.isNullOrEmpty() || value == token) return
        token = value
        changed()
    }

    /** This device's key, made once and kept: 32 random bytes, base64url without padding, as the gateway expects. */
    fun key(store: SecureStore): String? {
        store.read(KEY_ACCOUNT)?.takeIf { it.isNotEmpty() }?.let { return it }
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val value = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        return if (store.set(KEY_ACCOUNT, value) && store.read(KEY_ACCOUNT) == value) value else null
    }

    /** The registration was handed to the page at [origin], which sends it to its gateway. */
    fun handedOver(origin: String) {
        awaitingAnswer.add(origin)
        outcomes.remove(origin)
        changed()
    }

    /** The gateway at [origin] answered push.native.register. */
    fun answered(origin: String, outcome: PushStatus.Outcome) {
        awaitingAnswer.remove(origin)
        outcomes[origin] = outcome
        changed()
    }

    /** The row for the gateway at [origin], named [gatewayName]. */
    fun status(context: Context, origin: String?, gatewayName: String?): PushStatus = PushStatus.derive(
        PushStatus.Facts(
            configured = available,
            authorization = authorization(context),
            hasToken = token != null,
            handedOver = origin?.let { awaitingAnswer.contains(it) } ?: false,
            outcome = origin?.let { outcomes[it] },
            keyUnavailable = keyUnavailable,
            gatewayName = gatewayName,
        ),
    )
}

/**
 * A clear notice: `{ v: 1, kind: "clear", thread }`, sealed exactly as an alert is (issue
 * 212). The Gateway sends one when a thread's session was viewed elsewhere, to a device
 * that asked for them (the spec's acceptsClear), and the relay delivers it as a data-only
 * message, so the app tells it from an alert only by what the bytes open to.
 * core/fixtures/push-clear.json holds the cases this and the JavaScript test open.
 */
object SealedClear {
    /** The thread [sealed] clears, or null when it is not a clear this build reads. */
    fun thread(sealed: String?, key: String?): String? {
        val text = SealedNotice.plaintext(sealed, key) ?: return null
        return try {
            val json = JSONObject(text)
            if (json.optInt("v") != 1 || json.optString("kind") != "clear" || json.isNull("thread")) null
            else json.optString("thread").takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            null
        }
    }
}

/**
 * A notice the gateway sealed for this device: its category, the title (the session),
 * an optional subtitle (the agent, when it is not the gateway's default), the text, a
 * tag, the Control UI path a tap opens, the session it belongs to, its thread and how
 * strongly it interrupts (both added within version 1; an older gateway sends neither).
 *
 * The same shape and the same opening rule as mobile/NucleoNotify/SealedNotice.swift;
 * core/fixtures/push-notice.json holds the cases core/test/push-notice.test.js, the
 * iPhone's SealedNoticeParityTests and SealedNoticeParityTest here all open.
 */
data class SealedNotice(
    val v: Int,
    val category: String,
    val title: String,
    val subtitle: String?,
    val body: String,
    val tag: String,
    val path: String,
    val sessionKey: String?,
    val thread: String? = null,
    val interruption: String? = null,
    /** The Gateway's time it sent this alert, in milliseconds since the epoch, which a withdrawal is compared with ([Withdrawals.withdrawn]); an older gateway sends none. */
    val at: Double? = null,
) {
    companion object {
        /**
         * The notice inside [sealed], or null when it does not open with [key]: a wrong
         * key, a tampered or truncated message, or a version this build does not read.
         * Base64url of a 12-byte nonce, the AES-256-GCM ciphertext and the 16-byte tag,
         * which is Java's own layout once the nonce is split off. Nothing half-read is
         * ever returned.
         */
        fun open(sealed: String?, key: String?): SealedNotice? = plaintext(sealed, key)?.let { parse(it) }

        /** The JSON inside [sealed], or null when it does not open with [key]. */
        fun plaintext(sealed: String?, key: String?): String? {
            if (sealed.isNullOrEmpty() || key.isNullOrEmpty()) return null
            return try {
                val k = Base64.getUrlDecoder().decode(key.trimEnd('='))
                val b = Base64.getUrlDecoder().decode(sealed.trimEnd('='))
                if (k.size != 32 || b.size <= 28) return null
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, b, 0, 12))
                String(cipher.doFinal(b, 12, b.size - 12), Charsets.UTF_8)
            } catch (e: Exception) {
                null
            }
        }

        /** The opened JSON as a notice, or null for a version or a shape this build does not read. */
        fun parse(text: String): SealedNotice? = try {
            val json = JSONObject(text)
            if (json.optInt("v") != 1) {
                null
            } else {
                fun optional(name: String): String? =
                    if (json.has(name) && !json.isNull(name)) json.getString(name).takeIf { it.isNotEmpty() } else null
                SealedNotice(
                    v = 1,
                    category = json.getString("category"),
                    title = json.getString("title"),
                    subtitle = optional("subtitle"),
                    body = json.getString("body"),
                    tag = json.getString("tag"),
                    path = json.getString("path"),
                    sessionKey = optional("sessionKey"),
                    thread = optional("thread"),
                    interruption = optional("interruption"),
                    at = Withdrawals.time(json.opt("at")),
                )
            }
        } catch (e: Exception) {
            null
        }
    }

    /** The thread this notice belongs to: the tag Android holds its one notification under. */

    val threadKey: String
        get() = Attention.thread(thread, sessionKey, category)

    /** Whether this notice is time-sensitive, so it goes on a channel of high importance. */
    val timeSensitive: Boolean
        get() = Attention.timeSensitive(interruption, category)
}
