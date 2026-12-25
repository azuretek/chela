package com.azuretek.claw.android

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Attention notifications on a device (issues 205 and 212): what the notifier posts,
 * replaces and cancels, what the hosted page is given, and what a tap opens.
 *
 * - a notice is one notification per session thread on its category's channel, a
 *   second for the session replacing the first, approvals and questions on channels
 *   of high importance;
 * - nothing is posted while the app is in front;
 * - the page's own presence report, sent over its socket, cancels the viewed
 *   session's notification and leaves the others;
 * - a tap opens the app and hands the page the exact item's path, once;
 * - the page is told when the app leaves the screen, and finds the push hooks on
 *   `window.openclawShell` before its own script runs.
 *
 * The notices are the shared sealed fixtures (core/fixtures/push-notice.json), opened
 * with the app's own code, so what is posted is what a real push would post.
 */
@RunWith(AndroidJUnit4::class)
class AttentionNotificationTest {
    private val context: Context get() = Launch.context
    private val manager get() = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val marker get() = GatewayIdentity.bundled(context.assets).payloadAttributes.first()

    private fun notices(): List<SealedNotice> {
        val fixture = JSONObject(BundledSpec.text(context.assets, "fixtures/push-notice.json"))
        val cases = fixture.getJSONArray("cases")
        return (0 until cases.length()).map { SealedNotice.open(cases.getJSONObject(it).getString("sealed"), fixture.getString("key"))!! }
    }

    private fun shown(): Map<String, String> =
        manager.activeNotifications.filter { it.id == Attention.NOTIFICATION_ID && it.tag != null }.associate { it.tag to it.notification.channelId }

    @Before
    fun allow() {
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        manager.cancelAll()
        Foreground.inFront = false
    }

    @After
    fun tidy() {
        manager.cancelAll()
    }

    @Test
    fun aNoticeIsOneNotificationPerSessionOnItsCategorysChannel() {
        val all = notices()
        val approval = all.first { it.category == "approval-requested" && it.sessionKey == "agent:zed:media" && it.thread == null }
        val again = all.first { it.category == "approval-requested" && it.thread == "agent:zed:media" }
        val reply = all.first { it.category == "agent-finished" && it.thread != null }
        assertTrue(Notifier.show(context, approval))
        assertTrue(Notifier.show(context, reply))
        Launch.waitFor("two sessions' notifications", 5_000) { shown().size == 2 }
        assertTrue(Notifier.show(context, again))
        Launch.waitFor("the second approval to replace the first", 5_000) {
            manager.activeNotifications.any { it.tag == "agent:zed:media" && it.notification.extras.getString("android.text") == again.body }
        }
        assertEquals("one per session, the newer one kept", mapOf("agent:zed:media" to "approval-requested", "agent:ivy:garden" to "agent-finished"), shown())
        assertEquals(NotificationManager.IMPORTANCE_HIGH, manager.getNotificationChannel("approval-requested").importance)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, manager.getNotificationChannel("agent-question").importance)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, manager.getNotificationChannel("agent-finished").importance)
    }

    @Test
    fun aSealedClearCancelsItsThreadsNotificationOnly() {
        val clears = JSONObject(BundledSpec.text(context.assets, "fixtures/push-clear.json"))
        val first = clears.getJSONArray("cases").getJSONObject(0)
        val a = first.getString("thread")
        val b = "agent:main:dashboard:session-b"
        for (thread in listOf(a, b)) {
            assertTrue(Notifier.show(context, SealedNotice(1, "agent-finished", "t", null, "Reply ready", "tag-" + thread, "chat", thread, thread, "active")))
        }
        Launch.waitFor("both sessions' notifications", 5_000) { shown().keys == setOf(a, b) }
        // A clear shows nothing and applies whether the app is in front or not.
        Foreground.inFront = true
        Notifier.receive(context, first.getString("sealed"), clears.getString("key"))
        Launch.waitFor("the cleared session's notification to go", 5_000) { !shown().containsKey(a) }
        assertEquals("the other session's stays, and nothing new was posted", setOf(b), shown().keys)
    }

    @Test
    fun nothingIsPostedWhileTheAppIsInFront() {
        Foreground.inFront = true
        assertFalse(Notifier.show(context, notices().first()))
        Thread.sleep(300)
        assertTrue(shown().isEmpty())
    }

    @Test
    fun thePagesPresenceReportCancelsTheViewedSessionOnly() {
        val all = notices()
        Notifier.show(context, all.first { it.sessionKey == "agent:zed:media" })
        Notifier.show(context, all.first { it.sessionKey == "agent:ivy:garden" })
        Launch.waitFor("both notifications", 5_000) { shown().size == 2 }
        val report = "socket.send(JSON.stringify({ type: 'req', id: 'p1', method: 'push.presence.set', params: { visible: true, sessionKey: 'agent:zed:media', atLatest: false } }));"
        FakeGateway(payloadAttribute = marker, openSocket = true, onSocketOpen = report).use { gateway ->
            gateway.socketAnswer = FakeGateway.SocketAnswer.ACCEPT
            Launch.gateway(gateway.url, "hosted-token").use {
                Launch.waitFor("the report to reach the gateway", 30_000) { gateway.frames.any { f -> f.contains("p1") } }
                Launch.waitFor("the viewed session's notification to go", 10_000) { !shown().containsKey("agent:zed:media") }
                assertEquals("the other session's stays", setOf("agent:ivy:garden"), shown().keys)
                val frame = JSONObject(gateway.frames.first { f -> f.contains("p1") })
                assertEquals("the frame left as the page sent it", "agent:zed:media", frame.getJSONObject("params").getString("sessionKey"))
            }
        }
    }

    @Test
    fun aTapHandsThePageTheExactItemOnce() {
        val probe = "(window.openclawShell.takeAttentionPath().then(function (p) {" +
            " return window.openclawShell.takeAttentionPath().then(function (again) {" +
            " fetch('/report', { method: 'POST', body: JSON.stringify({ taken: p, again: again, hooks: typeof window.openclawShell.pushRegistration }) }); }); }), 'asked')"
        FakeGateway(payloadAttribute = marker, probe = probe).use { gateway ->
            val intent = Intent(context, MainActivity::class.java)
                .putExtra(GatewayStore.EXTRA_GATEWAY_URL, gateway.url)
                .putExtra(GatewayStore.EXTRA_SEED_TOKEN, "hosted-token")
                .setAction(Notifier.ACTION_OPEN)
                .putExtra(Notifier.EXTRA_PATH, "approve/appr-11")
            ActivityScenario.launch<MainActivity>(intent).use {
                Launch.waitFor("the page to take the tapped path", 30_000) { gateway.reports.any { r -> r.has("taken") } }
                val seen = gateway.reports.first { r -> r.has("taken") }
                assertEquals("approve/appr-11", seen.getString("taken"))
                assertTrue("a path is taken once", seen.isNull("again"))
                assertEquals("the registration hook is there for the page", "function", seen.getString("hooks"))
            }
        }
    }

    @Test
    fun leavingTheScreenTellsThePage() {
        val listen = "window.addEventListener('openclaw:shell-visibility', function (e) { fetch('/report', { method: 'POST', body: JSON.stringify({ visible: e.detail.visible }) }); });"
        FakeGateway(payloadAttribute = marker, openSocket = true, onSocketOpen = listen).use { gateway ->
            gateway.socketAnswer = FakeGateway.SocketAnswer.ACCEPT
            Launch.gateway(gateway.url, "hosted-token").use { scenario ->
                Launch.waitFor("the page's socket", 30_000) { gateway.sockets > 0 }
                Launch.waitFor("the session to sign in", 30_000) { Launch.onMain(scenario) { a -> a.session?.state?.phase == Pairing.Phase.AUTHENTICATED } }
                scenario.moveToState(Lifecycle.State.CREATED)
                Launch.waitFor("the page to hear the app left", 10_000) { gateway.reports.any { r -> r.has("visible") && !r.getBoolean("visible") } }
                assertFalse(Foreground.inFront)
                scenario.moveToState(Lifecycle.State.RESUMED)
                Launch.waitFor("the page to hear the app is back", 10_000) { gateway.reports.any { r -> r.has("visible") && r.getBoolean("visible") } }
                assertTrue(Foreground.inFront)
            }
        }
    }
}
