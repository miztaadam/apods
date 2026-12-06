package com.fenix.apods.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApodsAppearanceTest {

    @Test
    fun systemFollowsThePhone() {
        assertTrue(ApodsAppearance.SYSTEM.isDark(systemDark = true))
        assertFalse(ApodsAppearance.SYSTEM.isDark(systemDark = false))
    }

    @Test
    fun lightAndDarkIgnoreThePhone() {
        assertFalse(ApodsAppearance.LIGHT.isDark(systemDark = true))
        assertTrue(ApodsAppearance.DARK.isDark(systemDark = false))
    }

    @Test
    fun unknownOrMissingKeysFallBackToSystem() {
        assertEquals(ApodsAppearance.SYSTEM, ApodsAppearance.fromKey(null))
        assertEquals(ApodsAppearance.SYSTEM, ApodsAppearance.fromKey("SEPIA"))
        assertEquals(ApodsAppearance.DARK, ApodsAppearance.fromKey("DARK"))
    }
}
