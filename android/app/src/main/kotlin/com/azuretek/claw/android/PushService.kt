package com.azuretek.claw.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * Receives each sealed attention notice through Firebase (issue 205). The relay sends
 * Android a data message at high priority, so this runs whether the app is open or
 * not. It opens the notice with this device's key and hands it to [Notifier].
 */
class PushService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        val data = message.data
        if (data["probe"] == "1") return
        val sealed = data["sealed"] ?: return
        Notifier.receive(this, sealed, SecureStore(this).read(Push.KEY_ACCOUNT))
        // Any push is a trigger to catch up on what was withdrawn (Withdrawals), in case
        // the one that would have cancelled a notification here was dropped.
        WithdrawalsTrigger.fire()
    }

    /** A new token reaches the gateway the next time the page registers, which it does on every connect. */
    override fun onNewToken(token: String) {
        Push.receive(token)
    }
}

/**
 * This app's attention notifications, by the per-session rules (issue 212,
 * core/fixtures/attention.json):
 *
 * - none while the app is in front ([Foreground]): the page on screen is the notice;
 * - the session as the title, the agent (when the notice names one) on the line under
 *   it, the content as the text, and a tap that opens the app on the exact approval,
 *   question or reply;
 * - one notification per session thread, held under the thread as its tag, so the
 *   next alert for a session replaces the last rather than stacking;
 * - a channel per category, approvals and questions (time-sensitive) on channels of
 *   high importance, so they make a sound and peek in, and replies on default ones;
 * - a session's notification cancelled once the page reports it viewed ([clear]), or
 *   once a clear notice for its thread arrives because it was viewed elsewhere
 *   ([clearThread]); a clear shows nothing, whether the app is in front or not.
 *
 * A notice that cannot be opened is shown as a plain one rather than dropped.
 */
object Notifier {
    const val ACTION_OPEN = "com.azuretek.claw.android.OPEN_ATTENTION"
    const val EXTRA_PATH = "path"
    private const val UNREAD = "unread"

    /** The notice's own tag, kept on the notification so a withdrawal by tag finds it ([Withdrawals]). */
    const val EXTRA_TAG = "com.azuretek.claw.android.NOTICE_TAG"

    /** The Gateway's time the notice was sent, kept on the notification so a withdrawal spares a newer one ([Withdrawals]). */
    const val EXTRA_AT = "com.azuretek.claw.android.NOTICE_AT"

    private fun manager(context: Context) = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

    /** Every channel the app posts on, created once and kept: their names are what Android Settings lists. */
    fun channels(context: Context) {
        val manager = manager(context) ?: return
        for (c in Attention.channels) {
            val importance = if (c.high) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_DEFAULT
            manager.createNotificationChannel(NotificationChannel(c.id, c.name, importance).apply { description = c.description })
        }
    }

    /** Shows [notice], unless the app is in front. Returns whether a notification was posted. */
    fun show(context: Context, notice: SealedNotice?): Boolean {
        if (!Attention.showsSystemNotification(Foreground.inFront)) return false
        val manager = manager(context) ?: return false
        channels(context)
        val product = Naming.product(context.assets).ifEmpty { "Núcleo" }
        val thread = notice?.threadKey ?: UNREAD
        val channel = Attention.channel(notice?.category ?: "", notice?.timeSensitive ?: false)
        val text = notice?.body ?: "Something is waiting for you."
        val builder = Notification.Builder(context, channel.id)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(notice?.title ?: product)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(if (notice?.timeSensitive == true) Notification.CATEGORY_REMINDER else Notification.CATEGORY_MESSAGE)
            .setAutoCancel(true)
        notice?.subtitle?.let { builder.setSubText(it) }
        notice?.tag?.takeIf { it.isNotEmpty() }?.let { builder.addExtras(Bundle().apply { putString(EXTRA_TAG, it) }) }
        notice?.at?.let { builder.addExtras(Bundle().apply { putDouble(EXTRA_AT, it) }) }
        val open = Intent(context, MainActivity::class.java)
            .setAction(ACTION_OPEN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        notice?.path?.let { open.putExtra(EXTRA_PATH, it.take(2048)) }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        builder.setContentIntent(PendingIntent.getActivity(context, thread.hashCode(), open, flags))
        manager.notify(thread, Attention.NOTIFICATION_ID, builder.build())
        return true
    }

    /** One sealed message from the relay: a clear for a thread, or an alert to show. */
    fun receive(context: Context, sealed: String, key: String?) {
        val thread = SealedClear.thread(sealed, key)
        if (thread != null) clearThread(context, thread) else show(context, SealedNotice.open(sealed, key))
    }

    /** Cancels what a clear notice for [thread] removes: that thread's notification, and only it. */
    fun clearThread(context: Context, thread: String): List<String> {
        val manager = manager(context) ?: return emptyList()
        val cleared = Attention.cleared(delivered(context), thread)
        for (t in cleared) manager.cancel(t, Attention.NOTIFICATION_ID)
        return cleared
    }

    /** What is on screen, by thread, as the rules read it. */
    fun delivered(context: Context): List<Attention.Delivered> =
        manager(context)?.activeNotifications.orEmpty()
            .filter { it.id == Attention.NOTIFICATION_ID && it.tag != null }
            .map { Attention.Delivered(it.tag, it.tag) }

    /**
     * What is on screen as the withdrawal rule reads it: the thread is the Android tag, and
     * the notice's tag and the Gateway's time it was sent ride in its extras (none for one
     * posted before this build kept it, which counts as earlier than any withdrawal).
     */
    fun withdrawable(context: Context): List<Withdrawals.Delivered> =
        manager(context)?.activeNotifications.orEmpty()
            .filter { it.id == Attention.NOTIFICATION_ID && it.tag != null }
            .map { n ->
                val extras = n.notification.extras
                val at = if (extras?.containsKey(EXTRA_AT) == true) extras.getDouble(EXTRA_AT) else null
                Withdrawals.Delivered(n.tag, n.tag, extras?.getString(EXTRA_TAG), at)
            }

    /** Cancels the notifications the Gateway withdrew, by the Android tag each is posted under. */
    fun withdraw(context: Context, tags: List<String>) {
        val manager = manager(context) ?: return
        for (t in tags) manager.cancel(t, Attention.NOTIFICATION_ID)
    }

    /** Cancels what the page's presence [report] clears: the viewed session's notification, and only it. */
    fun clear(context: Context, report: Attention.Report?): List<String> {
        val manager = manager(context) ?: return emptyList()
        val cleared = Attention.cleared(delivered(context), report)
        for (thread in cleared) manager.cancel(thread, Attention.NOTIFICATION_ID)
        return cleared
    }
}

/** Whether the app's activity is started, which is what in front means for its notifications. */
object Foreground {
    @Volatile var inFront: Boolean = false
}
