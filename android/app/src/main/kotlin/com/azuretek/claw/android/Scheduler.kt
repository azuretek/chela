package com.azuretek.claw.android

import android.os.Handler
import android.os.Looper

/**
 * Where the pairing cadence and the login gate's deadlines run, injected.
 *
 * The same seam desktop/src/pairing.js has in createState's schedule and cancel, and
 * the iPhone's PairingClock: the rules these timers carry are about a DURATION, so a
 * test that proved them through the real clock would be racing everything else the
 * main thread is doing. The tests hand in a clock with no time in it; the app hands
 * in the main looper.
 */
interface Scheduler {
    /** A pending callback, which can be taken away again. Cancelling twice is harmless. */
    fun interface Pending {
        fun cancel()
    }

    /** Run [body] once, [millis] from now. */
    fun schedule(millis: Long, body: () -> Unit): Pending
}

/** The real clock: the main looper, so every callback lands on the thread that owns the views. */
class MainScheduler : Scheduler {
    private val handler = Handler(Looper.getMainLooper())

    override fun schedule(millis: Long, body: () -> Unit): Scheduler.Pending {
        val runnable = Runnable { body() }
        handler.postDelayed(runnable, millis)
        return Scheduler.Pending { handler.removeCallbacks(runnable) }
    }
}
