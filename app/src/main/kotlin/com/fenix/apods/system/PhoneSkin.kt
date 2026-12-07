package com.fenix.apods.system

import android.os.Build

/**
 * The phone maker's flavour of Android. Background and permission settings live in different
 * places on each, so setup advice is worded per skin.
 */
enum class PhoneSkin {
    COLOR_OS,
    ONE_UI,
    ANDROID;

    companion object {
        fun from(manufacturer: String, brand: String): PhoneSkin {
            val names = listOf(manufacturer, brand).map { it.trim().lowercase() }
            return when {
                names.any { it == "oppo" || it == "realme" } -> COLOR_OS
                names.any { it == "samsung" } -> ONE_UI
                else -> ANDROID
            }
        }

        val current: PhoneSkin by lazy { from(Build.MANUFACTURER.orEmpty(), Build.BRAND.orEmpty()) }
    }
}

/** Setup and reliability wording for one [PhoneSkin]. */
data class PhoneSkinCopy(
    val checklistTitle: String,
    val cdmSubtitle: String,
    val batteryTitle: String,
    val batterySubtitle: String,
    val restrictedSettingsHint: String,
    val setupBannerTitle: String,
    val settingsHeaderSubtitle: String,
    val settingsSectionLabel: String,
    val notificationRationale: String
) {
    fun allText(): List<String> = listOf(
        checklistTitle,
        cdmSubtitle,
        batteryTitle,
        batterySubtitle,
        restrictedSettingsHint,
        setupBannerTitle,
        settingsHeaderSubtitle,
        settingsSectionLabel,
        notificationRationale
    )

    companion object {
        private const val RATIONALE_TAIL = " and provide 1-tap ANC controls."

        fun forSkin(skin: PhoneSkin): PhoneSkinCopy = when (skin) {
            PhoneSkin.COLOR_OS -> PhoneSkinCopy(
                checklistTitle = "ColorOS 17 Reliability Checklist",
                cdmSubtitle = "Associates your AirPods with ColorOS wake-up",
                batteryTitle = "Battery Unrestricted (ColorOS)",
                batterySubtitle = "Also enable 'Allow background activity' in App battery management",
                restrictedSettingsHint = "ColorOS: allow restricted settings in App Info ⋮",
                setupBannerTitle = "Finish ColorOS 17 setup",
                settingsHeaderSubtitle = "Controls, hearing safety & ColorOS",
                settingsSectionLabel = "ColorOS 17 Reliability",
                notificationRationale = "Notifications keep Apods's background Bluetooth service alive on ColorOS 17$RATIONALE_TAIL"
            )
            PhoneSkin.ONE_UI -> PhoneSkinCopy(
                checklistTitle = "One UI Reliability Checklist",
                cdmSubtitle = "Lets One UI wake Apods when your AirPods are nearby",
                batteryTitle = "Battery Unrestricted (One UI)",
                batterySubtitle = "Set Battery to Unrestricted, then add Apods to Never auto sleeping apps",
                restrictedSettingsHint = "If greyed out: App info ⋮ → Allow restricted settings",
                setupBannerTitle = "Finish One UI setup",
                settingsHeaderSubtitle = "Controls, hearing safety & One UI",
                settingsSectionLabel = "One UI Reliability",
                notificationRationale = "Notifications keep Apods's background Bluetooth service alive on One UI$RATIONALE_TAIL"
            )
            PhoneSkin.ANDROID -> PhoneSkinCopy(
                checklistTitle = "Reliability Checklist",
                cdmSubtitle = "Lets Android wake Apods when your AirPods are nearby",
                batteryTitle = "Battery Unrestricted",
                batterySubtitle = "Set Battery to Unrestricted in App info",
                restrictedSettingsHint = "If greyed out: App info ⋮ → Allow restricted settings",
                setupBannerTitle = "Finish setup",
                settingsHeaderSubtitle = "Controls, hearing safety & reliability",
                settingsSectionLabel = "Reliability",
                notificationRationale = "Notifications keep Apods's background Bluetooth service alive$RATIONALE_TAIL"
            )
        }

        val current: PhoneSkinCopy by lazy { forSkin(PhoneSkin.current) }
    }
}
