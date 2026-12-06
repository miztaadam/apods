package com.fenix.apods.engine.audio

import com.fenix.apods.protocol.model.CustomEq
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneEqCurveTest {

    /** Band centres a stock 5-band Android Equalizer reports, in mHz. */
    private val fiveBands = intArrayOf(60_000, 230_000, 910_000, 3_600_000, 14_000_000)

    @Test
    fun flatSlidersGiveZeroGainOnEveryBand() {
        val levels = PhoneEqCurve.bandLevels(eq(50, 50, 50), fiveBands, -1500, 1500)
        assertArrayEquals(ShortArray(5), levels)
    }

    @Test
    fun sliderEndsMapToPlusMinusTenDecibels() {
        assertEquals(-1000, PhoneEqCurve.sliderToMillibels(0))
        assertEquals(0, PhoneEqCurve.sliderToMillibels(50))
        assertEquals(1000, PhoneEqCurve.sliderToMillibels(100))
        assertEquals(1000, PhoneEqCurve.sliderToMillibels(250))
    }

    @Test
    fun bandsOutsideTheAnchorsTakeTheNearestSlider() {
        val levels = PhoneEqCurve.bandLevels(eq(100, 50, 0), fiveBands, -1500, 1500)
        assertEquals(1000, levels[0].toInt())
        assertEquals(-1000, levels[4].toInt())
    }

    @Test
    fun bandsBetweenAnchorsAreInterpolatedOnLogFrequency() {
        // 1 kHz sits exactly on the mid anchor; 316 Hz is halfway (in log terms) from 100 Hz to 1 kHz.
        assertEquals(400, PhoneEqCurve.gainAt(1_000.0, eq(50, 70, 50)))
        assertEquals(500, PhoneEqCurve.gainAt(316.2278, eq(100, 50, 50)))
        val bass = PhoneEqCurve.bandLevels(eq(78, 52, 45), fiveBands, -1500, 1500)
        assertTrue("bass boost lifts the lowest band most", bass[0] > bass[1] && bass[1] > bass[2])
    }

    @Test
    fun levelsAreClampedToTheDeviceRange() {
        val levels = PhoneEqCurve.bandLevels(eq(100, 100, 0), fiveBands, -600, 600)
        assertEquals(600, levels[0].toInt())
        assertEquals(-600, levels[4].toInt())
    }

    private fun eq(low: Int, mid: Int, high: Int) = CustomEq(enabled = true, low = low, mid = mid, high = high)
}
