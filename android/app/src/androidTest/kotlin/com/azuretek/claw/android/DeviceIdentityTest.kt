package com.azuretek.claw.android

import android.webkit.WebStorage
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The page's device keypair outlives the web view's own storage, on a device.
 *
 * The Android equivalent of the iPhone's Keychain-backed identity: the capture script
 * from core/spec/device-identity.json posts the identity the page keeps in
 * localStorage, the app writes it to the Keystore, and when the web view's storage is
 * then wiped, which is what a reinstall does to the iPhone's, the next launch seeds it
 * back before the page reads it, so the page boots with the same keypair and the
 * gateway still knows the device.
 */
@RunWith(AndroidJUnit4::class)
class DeviceIdentityTest {
    private fun wipeWebStorage() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync { WebStorage.getInstance().deleteAllData() }
    }

    @Test
    fun thePagesKeypairOutlivesTheWebViewsOwnStorage() {
        val context = Launch.context
        val identity = DeviceIdentity(JSONObject(BundledSpec.text(context.assets, "spec/device-identity.json")))
        val store = DeviceIdentityStore(SecureStore(context))
        store.clear()
        wipeWebStorage()
        val minted = "{\"version\":1,\"deviceId\":\"instrumented-device\",\"publicKey\":\"example-public-key\"}"
        val marker = GatewayIdentity.bundled(context.assets).payloadAttributes.first()
        FakeGateway(payloadAttribute = marker, identityKey = identity.storageKey, mint = minted).use { gateway ->
            Launch.gateway(gateway.url, "instrumented-token").use {
                Launch.waitFor("the page to report", 30_000) { gateway.reports.isNotEmpty() }
                assertEquals("a first launch has nothing to seed", true, gateway.reports.first().isNull("identityAtBoot"))
                Launch.waitFor("the capture to persist the identity the page minted", 15_000) { store.read() == minted }
            }
            wipeWebStorage()
            gateway.reports.clear()
            Launch.gateway(gateway.url, "instrumented-token").use {
                Launch.waitFor("the page to report again", 30_000) { gateway.reports.isNotEmpty() }
                assertEquals("the page booted with the persisted keypair, seeded back at document start", minted, gateway.reports.first().optString("identityAtBoot"))
            }
        }
    }
}
