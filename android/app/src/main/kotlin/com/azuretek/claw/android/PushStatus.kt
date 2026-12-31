package com.azuretek.claw.android

import org.json.JSONObject

/**
 * What Settings, Notifications says about push on this device, in plain words: the
 * Android row the iPhone's mobile/Nucleo/PushStatus.swift draws there (#200).
 *
 * Every fact comes from [Push] and [PushBridge], which already hold them: whether this
 * build has the Firebase config, what Android answered about notifications, whether a
 * push token has arrived, whether this gateway's page was handed the registration, and
 * what the gateway answered when the page sent it with push.native.register. This only
 * maps those facts to one row, so the rules for push live in one place.
 */
data class PushStatus(val kind: Kind, val tone: String, val label: String, val detail: String, val action: String?) {
    enum class Kind { NOT_BUILT, NOT_ALLOWED, WAITING_FOR_TOKEN, REGISTERING, REGISTERED, FAILED, SWITCHED_OFF }

    enum class Authorization { NOT_ASKED, ALLOWED, DENIED }

    /** The gateway's answer to one push.native.register, as the page's socket carried it. */
    data class Outcome(val ok: Boolean, val code: String?, val message: String?, val relayReason: String?, val atMillis: Long)

    data class Facts(
        val configured: Boolean,
        val authorization: Authorization,
        val hasToken: Boolean,
        val handedOver: Boolean,
        val outcome: Outcome?,
        val keyUnavailable: Boolean = false,
        val gatewayName: String?,
    )

    /** What the row sends the page, in the shape core/ui/settings.js reads. */
    fun payload(): JSONObject = JSONObject()
        .put("kind", kindName(kind))
        .put("tone", tone)
        .put("label", label)
        .put("detail", detail)
        .put("action", action ?: JSONObject.NULL)

    companion object {
        /** The command the row's button runs: this app's notification settings in Android Settings. */
        const val OPEN_NOTIFICATION_SETTINGS = "openNotificationSettings"

        /** The kind names the iPhone sends, so the page reads one vocabulary. */
        fun kindName(kind: Kind): String = when (kind) {
            Kind.NOT_BUILT -> "notBuilt"
            Kind.NOT_ALLOWED -> "notAllowed"
            Kind.WAITING_FOR_TOKEN -> "waitingForToken"
            Kind.REGISTERING -> "registering"
            Kind.REGISTERED -> "registered"
            Kind.FAILED -> "failed"
            Kind.SWITCHED_OFF -> "switchedOff"
        }

        fun derive(facts: Facts, whenText: (Long) -> String = ::defaultWhen): PushStatus {
            if (!facts.configured) {
                return PushStatus(
                    Kind.NOT_BUILT, "muted", "Not in this build",
                    "This build was made without the Firebase config, so it cannot receive push notifications. A release build made with it can.",
                    null,
                )
            }
            if (facts.authorization == Authorization.DENIED) {
                return PushStatus(
                    Kind.NOT_ALLOWED, "warn", "Notifications off",
                    "Android is not allowing Núcleo to show notifications. Turn them on in Settings, then come back here.",
                    OPEN_NOTIFICATION_SETTINGS,
                )
            }
            val named = facts.gatewayName?.takeIf { it.isNotEmpty() }
            val gateway = named ?: "this gateway"
            val sentenceStart = named ?: "This gateway"
            val outcome = facts.outcome
            if (outcome != null) {
                if (outcome.ok) {
                    return PushStatus(
                        Kind.REGISTERED, "ok", "Registered",
                        "Registered with $gateway ${whenText(outcome.atMillis)}. It notifies this phone while Núcleo is closed or in the background.",
                        null,
                    )
                }
                if (isSwitchedOff(outcome.code, outcome.message)) {
                    return PushStatus(
                        Kind.SWITCHED_OFF, "muted", "Off on the gateway",
                        "$sentenceStart has native push switched off, so it sends no notifications to phones.",
                        null,
                    )
                }
                return PushStatus(Kind.FAILED, "err", "Registration failed", failureReason(outcome.code, outcome.message, outcome.relayReason), null)
            }
            if (facts.keyUnavailable) {
                return PushStatus(
                    Kind.FAILED, "err", "Registration failed",
                    "Núcleo could not keep its push key in the Android Keystore, so it had nothing to register. Reopening the app tries again.",
                    null,
                )
            }
            if (facts.handedOver) {
                return PushStatus(Kind.REGISTERING, "muted", "Registering", "Registering this phone with $gateway. The answer appears here.", null)
            }
            if (facts.hasToken) {
                return PushStatus(
                    Kind.REGISTERING, "muted", "Registering",
                    "This phone has its push token, and $gateway has not asked for it yet. The gateway's page asks each time it connects; a gateway without native push never does.",
                    null,
                )
            }
            if (facts.authorization == Authorization.NOT_ASKED) {
                return PushStatus(
                    Kind.WAITING_FOR_TOKEN, "muted", "Waiting for a push token",
                    "Núcleo asks to send notifications the next time it connects to a gateway, and gets a push token once you allow them.",
                    null,
                )
            }
            return PushStatus(
                Kind.WAITING_FOR_TOKEN, "muted", "Waiting for a push token",
                "Notifications are allowed. Waiting for Firebase to issue this phone's push token, which needs a network connection.",
                null,
            )
        }

        /** The gateway answers a switched-off push with UNAVAILABLE and its own sentence; a relay failure is UNAVAILABLE too. */
        fun isSwitchedOff(code: String?, message: String?): Boolean =
            code == "UNAVAILABLE" && (message ?: "").contains("switched off", ignoreCase = true)

        /** The gateway's refusal, in plain words: each case is one of the refusals push.native.register makes. */
        fun failureReason(code: String?, message: String?, relayReason: String?): String {
            val text = (message ?: "").trim()
            fun says(phrase: String) = text.contains(phrase, ignoreCase = true)
            return when {
                says("reaches no device") -> "The push relay says this phone's push token reaches no device. Reopening Núcleo gets a fresh token."
                says("did not register this device") -> when (relayReason) {
                    "relay-unreachable" -> "The gateway could not reach the push relay. It tries again the next time Núcleo connects."
                    "relay-refused" -> "The push relay refused to register this phone. It tries again the next time Núcleo connects."
                    else -> "The push relay did not register this phone. It tries again the next time Núcleo connects."
                }
                says("requires a paired device") -> "This connection is not a paired device, so the gateway has nowhere to keep the registration. Pair this phone with the gateway."
                says("authenticated user profile") -> "The gateway has roles switched on and this connection is not signed in to a user profile."
                says("invalid native push registration") -> "The gateway refused the token or key this phone sent as malformed."
                says("unknown method") -> "This gateway does not offer native push. It needs a version with push.native.register."
                says("scope") -> "This connection is not allowed to register for push. It needs write access to the gateway."
                text.isNotEmpty() -> "The gateway said: $text"
                !code.isNullOrEmpty() -> "The gateway refused the registration ($code)."
                else -> "The gateway refused the registration without a reason."
            }
        }

        /** The observer's { type: "outcome" } payload, read defensively: it comes from a page this app does not own. */
        fun outcome(body: JSONObject, atMillis: Long): Outcome {
            fun text(key: String): String? = (body.opt(key) as? String)?.takeIf { it.isNotEmpty() }
            return Outcome(body.opt("ok") == true, text("code"), text("message"), text("reason"), atMillis)
        }

        /** "today at 8:41 PM" or "on Dec 22 at 8:41 PM", in the device's own format. */
        fun defaultWhen(atMillis: Long): String {
            val at = java.util.Calendar.getInstance().apply { timeInMillis = atMillis }
            val now = java.util.Calendar.getInstance()
            val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(at.time)
            val today = at.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR) &&
                at.get(java.util.Calendar.DAY_OF_YEAR) == now.get(java.util.Calendar.DAY_OF_YEAR)
            if (today) return "today at $time"
            return "on " + java.text.SimpleDateFormat("MMM d", java.util.Locale.getDefault()).format(at.time) + " at " + time
        }

        /** One origin string for a page and a gateway address, a default port dropped, as the iPhone's PushStatus.origin. */
        fun origin(raw: String?): String? = try {
            val uri = java.net.URI(raw ?: return null)
            val scheme = uri.scheme?.lowercase() ?: return null
            val host = uri.host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            val defaultPort = if (scheme == "https") 443 else if (scheme == "http") 80 else -2
            if (uri.port < 0 || uri.port == defaultPort) "$scheme://$host" else "$scheme://$host:${uri.port}"
        } catch (e: Exception) {
            null
        }
    }
}
