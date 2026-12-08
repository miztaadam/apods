package com.fenix.apods.engine.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdvertAddressTrackerTest {

    @Test
    fun classifiesAddressKindsFromTheTopBits() {
        assertEquals(AdvertAddressTracker.Kind.STATIC_RANDOM, AdvertAddressTracker.kindOf("C3:11:22:33:44:55"))
        assertEquals(AdvertAddressTracker.Kind.STATIC_RANDOM, AdvertAddressTracker.kindOf("FF:11:22:33:44:55"))
        assertEquals(AdvertAddressTracker.Kind.ROTATING_PRIVATE, AdvertAddressTracker.kindOf("70:81:94:0D:FB:AA"))
        assertEquals(AdvertAddressTracker.Kind.OTHER, AdvertAddressTracker.kindOf("2A:11:22:33:44:55"))
        assertEquals(AdvertAddressTracker.Kind.OTHER, AdvertAddressTracker.kindOf("nonsense"))
    }

    @Test
    fun reportsFirstSightingAndChangesPerKindOnly() {
        val tracker = AdvertAddressTracker()
        assertTrue(tracker.onOurAdvert("C3:11:22:33:44:55", 0L)!!.contains("static random"))
        assertNull(tracker.onOurAdvert("C3:11:22:33:44:55", 1_000L))

        // A different kind is a first sighting for that kind, not a change of the static one.
        assertTrue(tracker.onOurAdvert("70:81:94:0D:FB:AA", 2_000L)!!.startsWith("Your AirPods advertise from"))
        assertNull(tracker.onOurAdvert("C3:11:22:33:44:55", 3_000L))

        val changed = tracker.onOurAdvert("70:81:94:0D:FB:AB", 6 * 60_000L)!!
        assertTrue(changed, changed.contains("70:81:94:0D:FB:AA -> 70:81:94:0D:FB:AB after 5 min (change 1)"))

        assertEquals(
            "static random C3:11:22:33:44:55 for 6 min, 0 changes; " +
                "rotating private 70:81:94:0D:FB:AB for 0 min, 1 changes",
            tracker.summary(6 * 60_000L)
        )
    }
}
