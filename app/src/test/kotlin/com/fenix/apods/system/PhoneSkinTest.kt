package com.fenix.apods.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PhoneSkinTest {

    @Test
    fun oppoAndRealmeMapToColorOs() {
        assertEquals(PhoneSkin.COLOR_OS, PhoneSkin.from(manufacturer = "OPPO", brand = "OPPO"))
        assertEquals(PhoneSkin.COLOR_OS, PhoneSkin.from(manufacturer = "realme", brand = "realme"))
    }

    @Test
    fun samsungMapsToOneUi() {
        assertEquals(PhoneSkin.ONE_UI, PhoneSkin.from(manufacturer = "samsung", brand = "samsung"))
    }

    @Test
    fun brandIsUsedWhenManufacturerIsUnknown() {
        assertEquals(PhoneSkin.ONE_UI, PhoneSkin.from(manufacturer = "", brand = "Samsung"))
    }

    @Test
    fun anyOtherMakerIsPlainAndroid() {
        assertEquals(PhoneSkin.ANDROID, PhoneSkin.from(manufacturer = "Google", brand = "google"))
        assertEquals(PhoneSkin.ANDROID, PhoneSkin.from(manufacturer = "", brand = ""))
    }

    @Test
    fun oneUiCopyNeverMentionsColorOs() {
        PhoneSkinCopy.forSkin(PhoneSkin.ONE_UI).allText().forEach { line ->
            assertFalse("One UI copy mentions ColorOS: $line", line.contains("ColorOS"))
        }
    }

    @Test
    fun plainAndroidCopyNamesNoSkin() {
        PhoneSkinCopy.forSkin(PhoneSkin.ANDROID).allText().forEach { line ->
            assertFalse("Android copy mentions ColorOS: $line", line.contains("ColorOS"))
            assertFalse("Android copy mentions One UI: $line", line.contains("One UI"))
        }
    }

    @Test
    fun oneUiBatteryAdviceNamesSamsungSettings() {
        val copy = PhoneSkinCopy.forSkin(PhoneSkin.ONE_UI)
        assertEquals(true, copy.batterySubtitle.contains("Never auto sleeping apps"))
    }

    @Test
    fun colorOsCopyKeepsTodaysWording() {
        val copy = PhoneSkinCopy.forSkin(PhoneSkin.COLOR_OS)
        assertEquals("ColorOS 17 Reliability Checklist", copy.checklistTitle)
        assertEquals("Finish ColorOS 17 setup", copy.setupBannerTitle)
        assertEquals("ColorOS 17 Reliability", copy.settingsSectionLabel)
    }
}
