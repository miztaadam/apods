package com.fenix.apods.hiddenapi

import org.lsposed.hiddenapibypass.HiddenApiBypass

/**
 * Pure-ART hidden API exemption bridge verified on Android 17 / ColorOS 17 (`CPH2841`).
 * No JNI or NDK binary is required.
 */
object HiddenApiBridge {

    @Volatile
    private var exempted: Boolean = false

    /**
     * Grants hidden API exemptions for `android.bluetooth`, `android.os`, and
     * `com.android.modules.utils` classes (needed for Shizuku `SynchronousResultReceiver`).
     * Safe, thread-safe, and idempotent to call multiple times or from JVM unit tests.
     */
    fun ensureExemptions(): Boolean {
        if (exempted) return true
        return synchronized(this) {
            if (exempted) return@synchronized true
            val granted = try {
                HiddenApiBypass.addHiddenApiExemptions(
                    "Landroid/bluetooth/",
                    "Landroid/os/",
                    "Lcom/android/modules/utils/"
                )
            } catch (_: Throwable) {
                false
            }
            exempted = granted
            granted
        }
    }
}
