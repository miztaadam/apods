package com.fenix.apods.engine.store

import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.ble.BleAdResult
import com.fenix.apods.protocol.model.DataSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoConnectTraceTest {

    private class FakeClock(var elapsedMs: Long = 10_000L) : MonotonicClock {
        override fun elapsedRealtimeMs(): Long = elapsedMs
    }

    private val mac = "AA:BB:CC:DD:EE:FF"

    private fun lidAd(open: Boolean, counter: Int = 1) = BleAdResult(
        batteries = emptyList(),
        leftInEar = false,
        rightInEar = false,
        lidOpen = open,
        primaryIsLeft = true,
        modelId = 0x2027,
        source = DataSource.BLE_BUDS,
        lidOpenCounter = counter
    )

    private fun newReconciler(clock: FakeClock, lines: MutableList<String>) =
        ApodsStateReconciler(clock = clock, trace = { lines.add(it) }).also {
            it.setTargetDevice(mac, "Test Pro 3")
        }

    @Test
    fun lidOpenThatConnectsIsTracedOnceAndARunOfIdenticalAdvertsAddsNothing() {
        val clock = FakeClock()
        val lines = mutableListOf<String>()
        val reconciler = newReconciler(clock, lines)

        reconciler.onBleAdvertisement(mac, lidAd(open = true), -50)
        clock.elapsedMs += 100
        reconciler.onBleAdvertisement(mac, lidAd(open = true), -50)
        clock.elapsedMs += 100
        reconciler.onBleAdvertisement(mac, lidAd(open = true), -50)

        assertEquals(1, lines.size)
        assertTrue(lines[0], lines[0].startsWith("Lid open -> connecting (try 1 of 3)"))
        assertTrue(lines[0], lines[0].contains("-50 dBm"))
    }

    @Test
    fun lidOpenWhileAlreadyConnectedNamesThePhase() {
        val clock = FakeClock()
        val lines = mutableListOf<String>()
        val reconciler = newReconciler(clock, lines)
        reconciler.onConnectionPhaseChanged(ConnectionPhase.READY)

        reconciler.onBleAdvertisement(mac, lidAd(open = true), -50)

        assertEquals(1, lines.size)
        assertTrue(lines[0], lines[0].startsWith("Lid open, not connecting: already READY"))
    }

    @Test
    fun lidOpenDuringAHandoffHoldNamesTheHold() {
        val clock = FakeClock()
        val lines = mutableListOf<String>()
        val reconciler = newReconciler(clock, lines)
        reconciler.setHandoffSuppressed(true)

        reconciler.onBleAdvertisement(mac, lidAd(open = true), -50)

        assertEquals(1, lines.size)
        assertTrue(lines[0], lines[0].startsWith("Lid open, not connecting: handoff hold"))
    }

    @Test
    fun lidThatNeverLooksClosedIsTracedAsAlreadyOpen() {
        val clock = FakeClock()
        val lines = mutableListOf<String>()
        val reconciler = newReconciler(clock, lines)

        // Three open-lid tries, then the same open advert keeps arriving with no close between.
        reconciler.onBleAdvertisement(mac, lidAd(open = true), -50)
        clock.elapsedMs += 4_100
        reconciler.onBleAdvertisement(mac, lidAd(open = true), -50)
        clock.elapsedMs += 4_100
        reconciler.onBleAdvertisement(mac, lidAd(open = true), -50)
        clock.elapsedMs += 4_100
        reconciler.onBleAdvertisement(mac, lidAd(open = true), -50)

        assertEquals(4, lines.size)
        assertTrue(lines[1], lines[1].startsWith("Lid open -> connecting (try 2 of 3)"))
        assertTrue(lines[2], lines[2].startsWith("Lid open -> connecting (try 3 of 3)"))
        assertTrue(lines[3], lines[3].startsWith("Lid open, not connecting: lid was already open"))
    }

    @Test
    fun closeThenReopenIsTracedAndConnectsAgain() {
        val clock = FakeClock()
        val lines = mutableListOf<String>()
        val reconciler = newReconciler(clock, lines)

        reconciler.onBleAdvertisement(mac, lidAd(open = true), -50)
        clock.elapsedMs += 3_000
        reconciler.onBleAdvertisement(mac, lidAd(open = false), -50)
        clock.elapsedMs += 3_000
        reconciler.onBleAdvertisement(mac, lidAd(open = true, counter = 2), -50)

        assertEquals(3, lines.size)
        assertTrue(lines[1], lines[1].startsWith("Lid closed"))
        assertTrue(lines[2], lines[2].startsWith("Lid open -> connecting (try 1 of 3)"))
    }

    @Test
    fun advertsGoingQuietWithTheLidOpenIsTraced() {
        val clock = FakeClock()
        val lines = mutableListOf<String>()
        val reconciler = newReconciler(clock, lines)

        reconciler.onBleAdvertisement(mac, lidAd(open = true), -50)
        clock.elapsedMs += 6_000
        reconciler.onBleTick()
        reconciler.onBleTick()

        assertEquals(2, lines.size)
        assertTrue(lines[1], lines[1].startsWith("No advert from the AirPods for 6 s; lid treated as closed"))
    }

    @Test
    fun traceKeepsOnlyTheNewestEntries() {
        val clock = FakeClock()
        val logged = mutableListOf<String>()
        val trace = AutoConnectTrace(clock = clock, wallClockMs = { 0L }, capacity = 3, logcat = { logged.add(it) })

        for (i in 1..5) trace.record("line $i")

        assertEquals(listOf("line 3", "line 4", "line 5"), trace.entries.value.map { it.message })
        assertEquals(5, logged.size)
    }
}
