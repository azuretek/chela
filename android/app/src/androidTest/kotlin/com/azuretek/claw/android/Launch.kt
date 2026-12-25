package com.azuretek.claw.android

import android.content.Intent
import android.os.SystemClock
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.fail

/** Shared launch and wait helpers for the gateway sign-in tests. Every wait is bounded. */
object Launch {
    val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    fun gateway(url: String, token: String? = null): ActivityScenario<MainActivity> {
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(GatewayConfig.EXTRA_GATEWAY_URL, url)
        if (token != null) intent.putExtra(GatewayConfig.EXTRA_SEED_TOKEN, token)
        return ActivityScenario.launch(intent)
    }

    fun <T> onMain(scenario: ActivityScenario<MainActivity>, block: (MainActivity) -> T): T {
        var out: Result<T>? = null
        scenario.onActivity { out = runCatching { block(it) } }
        return out!!.getOrThrow()
    }

    /** Poll [condition] every 100 ms until it holds, failing with [what] after [timeoutMs]. */
    fun waitFor(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val until = SystemClock.uptimeMillis() + timeoutMs
        while (!condition()) {
            if (SystemClock.uptimeMillis() > until) fail("timed out after " + timeoutMs + " ms waiting for " + what)
            Thread.sleep(100)
        }
    }

    /** Evaluate [script] in [view] on the main thread and return its JSON result, bounded. */
    fun evaluate(scenario: ActivityScenario<MainActivity>, view: (MainActivity) -> WebView, script: String): String? {
        val latch = CountDownLatch(1)
        var result: String? = null
        scenario.onActivity { activity -> view(activity).evaluateJavascript(script) { result = it; latch.countDown() } }
        return if (latch.await(5, TimeUnit.SECONDS)) result else null
    }
}
