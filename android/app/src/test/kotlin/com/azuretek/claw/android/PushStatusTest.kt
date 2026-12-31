package com.azuretek.claw.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Settings, Notifications row on Android: each state from the facts the push path records, as the iPhone's PushStatusTests. */
class PushStatusTest {
    private val base = PushStatus.Facts(
        configured = true,
        authorization = PushStatus.Authorization.ALLOWED,
        hasToken = false,
        handedOver = false,
        outcome = null,
        gatewayName = "Home",
    )

    private fun kind(facts: PushStatus.Facts) = PushStatus.derive(facts) { "today at 9:00 AM" }.kind

    @Test
    fun eachFactLeadsToItsRow() {
        assertEquals(PushStatus.Kind.NOT_BUILT, kind(base.copy(configured = false)))
        assertEquals(PushStatus.Kind.NOT_ALLOWED, kind(base.copy(authorization = PushStatus.Authorization.DENIED)))
        assertEquals(PushStatus.Kind.WAITING_FOR_TOKEN, kind(base))
        assertEquals(PushStatus.Kind.WAITING_FOR_TOKEN, kind(base.copy(authorization = PushStatus.Authorization.NOT_ASKED)))
        assertEquals(PushStatus.Kind.REGISTERING, kind(base.copy(hasToken = true)))
        assertEquals(PushStatus.Kind.REGISTERING, kind(base.copy(handedOver = true)))
        assertEquals(PushStatus.Kind.FAILED, kind(base.copy(keyUnavailable = true)))
        val ok = PushStatus.Outcome(true, null, null, null, 0)
        assertEquals(PushStatus.Kind.REGISTERED, kind(base.copy(outcome = ok)))
        val off = PushStatus.Outcome(false, "UNAVAILABLE", "native push is switched off on this Gateway", null, 0)
        assertEquals(PushStatus.Kind.SWITCHED_OFF, kind(base.copy(outcome = off)))
        val refused = PushStatus.Outcome(false, "UNAVAILABLE", "the push relay did not register this device", "relay-unreachable", 0)
        assertEquals(PushStatus.Kind.FAILED, kind(base.copy(outcome = refused)))
    }

    @Test
    fun theRowNamesTheGatewayAndOffersTheWayToSettingsOnlyWhenRefused() {
        val registered = PushStatus.derive(base.copy(outcome = PushStatus.Outcome(true, null, null, null, 0))) { "today at 9:00 AM" }
        assertEquals("Registered with Home today at 9:00 AM. It notifies this phone while Núcleo is closed or in the background.", registered.detail)
        assertNull(registered.action)
        val refused = PushStatus.derive(base.copy(authorization = PushStatus.Authorization.DENIED))
        assertEquals(PushStatus.OPEN_NOTIFICATION_SETTINGS, refused.action)
        assertEquals("notAllowed", PushStatus.kindName(refused.kind))
        assertTrue(PushStatus.failureReason(null, "unknown method: push.native.register", null).contains("push.native.register"))
    }

    @Test
    fun anOriginDropsItsDefaultPort() {
        assertEquals("https://gw.example", PushStatus.origin("https://gw.example:443/chat"))
        assertEquals("http://127.0.0.1:8080", PushStatus.origin("http://127.0.0.1:8080/"))
        assertNull(PushStatus.origin("not a url"))
    }
}
