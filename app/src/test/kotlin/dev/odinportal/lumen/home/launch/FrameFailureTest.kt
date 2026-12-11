package dev.odinportal.lumen.home.launch

import android.accessibilityservice.AccessibilityService
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameFailureTest {
    @Test
    fun onlyASecureWindowCountsAsNeverLookable() {
        assertTrue(FrameFailure.isSecureWindow(AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW))
    }

    @Test
    fun aPassingFailureDuringARotationDoesNotLiftTheCover() {
        // a window mid-transition (the screen rotating as a landscape-locked game opens), an internal error, a request
        // too soon: asked again on the next look instead of revealing the game's loading screen at once
        assertFalse(FrameFailure.isSecureWindow(AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_WINDOW))
        assertFalse(FrameFailure.isSecureWindow(AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR))
        assertFalse(FrameFailure.isSecureWindow(AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT))
        assertFalse(FrameFailure.isSecureWindow(AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY))
    }
}
