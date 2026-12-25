package com.azuretek.claw.android

/**
 * A clock with no time in it: pending callbacks, fired on demand, shortest delay first
 * so a beat can re-arm the next one. The mirror of fakeClock() in
 * desktop/test/pairing.test.js and the TestClock in PairingParityTests.swift.
 */
class TestScheduler : Scheduler {
    private class Entry(val id: Int, val delay: Long, val body: () -> Unit)

    private val pending = mutableListOf<Entry>()
    private var sequence = 0

    override fun schedule(millis: Long, body: () -> Unit): Scheduler.Pending {
        val id = ++sequence
        pending.add(Entry(id, millis, body))
        return Scheduler.Pending { pending.removeAll { it.id == id } }
    }

    /** Every delay armed now. */
    val delays: List<Long> get() = pending.map { it.delay }

    val armed: Int get() = pending.size

    /** Fire what is pending now, shortest first; what a callback arms waits for the next tick. */
    fun tick() {
        for (entry in pending.sortedBy { it.delay }.toList()) {
            if (pending.remove(entry)) entry.body()
        }
    }
}
