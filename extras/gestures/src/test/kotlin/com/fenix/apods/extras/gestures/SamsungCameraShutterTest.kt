package com.fenix.apods.extras.gestures

import org.junit.Assert.assertEquals
import org.junit.Test

class SamsungCameraShutterTest {

    /** Nodes read from Samsung Camera's photo mode on a Galaxy Z Fold 8 (One UI 9) cover screen. */
    private val samsungPhotoNodes = listOf(
        ShutterNodeCandidate(
            viewIdResourceName = "com.sec.android.app.camera:id/floating_shutter_reverse_rotatable_layout",
            contentDescription = "",
            text = "",
            className = "android.view.ViewGroup",
            clickable = false,
            boundsCenterX = 624f,
            boundsCenterY = 986f
        ),
        ShutterNodeCandidate(
            viewIdResourceName = "com.sec.android.app.camera:id/floating_shutter_container",
            contentDescription = "",
            text = "",
            className = "android.view.ViewGroup",
            clickable = false,
            boundsCenterX = 624f,
            boundsCenterY = 986f
        ),
        ShutterNodeCandidate(
            viewIdResourceName = "com.sec.android.app.camera:id/center_button_container",
            contentDescription = "Take picture",
            text = "",
            className = "android.widget.FrameLayout",
            clickable = true,
            boundsCenterX = 625f,
            boundsCenterY = 1612f
        ),
        ShutterNodeCandidate(
            viewIdResourceName = "com.sec.android.app.camera:id/shutter_area",
            contentDescription = "",
            text = "",
            className = "android.widget.RelativeLayout",
            clickable = false,
            boundsCenterX = 624f,
            boundsCenterY = 1612f
        )
    )

    @Test
    fun samsungCameraShutterIsTheTakePictureButtonNotTheFullScreenLayers() {
        assertEquals(
            ShutterTarget.NodeIndex(2),
            CameraShutterMatcher.findTarget(
                packageName = "com.sec.android.app.camera",
                nodes = samsungPhotoNodes,
                calibratedPoints = emptyMap(),
                screenWidthPx = 1248,
                screenHeightPx = 1972,
                isCameraApp = true
            )
        )
    }

    @Test
    fun defaultCameraIsThePhonesOwnCameraApp() {
        assertEquals("com.sec.android.app.camera", preferredCameraPackage("com.sec.android.app.camera"))
        assertEquals("com.oplus.camera", preferredCameraPackage("com.oplus.camera"))
    }

    @Test
    fun defaultCameraFallsBackWhenThereIsNoSingleDefault() {
        // "android" is the system chooser, shown when several camera apps share the intent.
        assertEquals("com.oplus.camera", preferredCameraPackage("android"))
        assertEquals("com.oplus.camera", preferredCameraPackage(null))
        assertEquals("com.oplus.camera", preferredCameraPackage(" "))
    }

    @Test
    fun samsungCameraIsOfferedAsAPreset() {
        assertEquals(true, PRESET_CAMERA_PACKAGES.any { it.first == "com.sec.android.app.camera" })
    }
}
