package com.fenix.apods.extras.gestures

import org.junit.Assert.assertEquals
import org.junit.Test

class AccessibilityAppsListLabelTest {

    @Test
    fun samsungCallsTheListInstalledApps() {
        assertEquals("Installed apps", accessibilityAppsListLabel("samsung"))
        assertEquals("Installed apps", accessibilityAppsListLabel("Samsung"))
    }

    @Test
    fun otherPhonesKeepDownloadedApps() {
        assertEquals("Downloaded apps", accessibilityAppsListLabel("OPPO"))
        assertEquals("Downloaded apps", accessibilityAppsListLabel("Google"))
        assertEquals("Downloaded apps", accessibilityAppsListLabel(""))
    }
}
