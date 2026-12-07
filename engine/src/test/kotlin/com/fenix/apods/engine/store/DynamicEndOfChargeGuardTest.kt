package com.fenix.apods.engine.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DynamicEndOfChargeGuardTest {

    @Test
    fun noChoiceMadeLeavesTheEarbudsAlone() {
        val guard = DynamicEndOfChargeGuard(wanted = null)

        assertNull(guard.onReported(true))
        assertNull(guard.onReported(false))
    }

    @Test
    fun reportMatchingTheChoiceNeedsNothing() {
        val guard = DynamicEndOfChargeGuard(wanted = false)

        assertNull(guard.onReported(false))
    }

    @Test
    fun earbudsTurningTheHoldBackOnAreSwitchedOffAgain() {
        val guard = DynamicEndOfChargeGuard(wanted = false)

        assertEquals(false, guard.onReported(true))
    }

    @Test
    fun reappliesOnlyOncePerConnectionSoItNeverFightsAnotherDevice() {
        val guard = DynamicEndOfChargeGuard(wanted = false)

        assertEquals(false, guard.onReported(true))
        assertNull(guard.onReported(true))

        guard.onConnectionLost()

        assertEquals(false, guard.onReported(true))
    }

    @Test
    fun aNewChoiceReplacesTheOldOneAndResetsTheAttempt() {
        val guard = DynamicEndOfChargeGuard(wanted = false)
        assertEquals(false, guard.onReported(true))

        guard.choose(true)

        assertNull(guard.onReported(true))
        assertEquals(true, guard.onReported(false))
    }
}
