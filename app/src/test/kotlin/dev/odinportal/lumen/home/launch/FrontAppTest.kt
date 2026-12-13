package dev.odinportal.lumen.home.launch

import org.junit.Assert.assertEquals
import org.junit.Test

class FrontAppTest {
    private val lumen = "dev.odinportal.lumen.home"

    @Test
    fun aGameBroughtBackWithoutAnActivityEventIsSeenFromTheWindowList() {
        // Zelda (Peanuts) resumed by moving its task sends no activity event: Lumen's own last event must not win, or
        // Home held opens no quick panel
        assertEquals("dev.nxnative.android.peanuts", FrontApp.of(lumen, lumen) { "dev.nxnative.android.peanuts" })
    }

    @Test
    fun anotherAppsOwnEventIsTrustedWithoutAskingTheWindowList() {
        assertEquals("app.gamenative", FrontApp.of("app.gamenative", lumen) { error("not asked") })
    }

    @Test
    fun lumenInFrontStaysLumen() {
        assertEquals(lumen, FrontApp.of(lumen, lumen) { lumen })
        // no window to go on: the events' answer stands
        assertEquals(lumen, FrontApp.of(lumen, lumen) { null })
        assertEquals("com.game", FrontApp.of(null, lumen) { "com.game" })
    }
}
