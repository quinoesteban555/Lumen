package dev.odinportal.lumen.home.launch

import android.app.Notification
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Quick settings' notifications list the ongoing ones too (user, 2026-12-10: only two of five showed). */
class NoticeShownTest {
    private val lumen = "dev.odinportal.lumen.home"

    @Test
    fun ongoingNotificationsAreListed() {
        val ongoing = Notification.FLAG_ONGOING_EVENT or Notification.FLAG_NO_CLEAR or Notification.FLAG_FOREGROUND_SERVICE
        assertTrue(noticeShown("com.kei.pulse", lumen, ongoing, "PULSE"))
        assertTrue(noticeShown("com.android.vending", lumen, Notification.FLAG_AUTO_CANCEL, "Looking for a new game?"))
    }

    @Test
    fun summariesUntitledAndLumensOwnAreLeftOut() {
        assertFalse(noticeShown("com.kei.pulse", lumen, Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_ONGOING_EVENT, "PULSE"))
        assertFalse(noticeShown("com.kei.pulse", lumen, 0, null))
        assertFalse(noticeShown("com.kei.pulse", lumen, 0, " "))
        assertFalse(noticeShown(lumen, lumen, 0, "Downloading"))
    }
}
