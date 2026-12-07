package dev.odinportal.lumen.home.screens

import dev.odinportal.lumen.core.settings.UiSettings
import dev.odinportal.lumen.home.shell.ShellPreferenceDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Hide button guide" lives in Theme and Display and counts as changed once turned off. */
class HintsAutoHideRowTest {
    private fun changed(settings: UiSettings): Set<String> {
        val d = ShellPreferenceDefaults
        return changedSettings(
            settings, null, d.SWAP_CONFIRM_BACK, d.INTERFACE_SOUNDS, d.SOUND_VOLUME, d.TRAILER_SOUND, null, d.GAME_SONGS,
            d.SONGS_WITHOUT_TRAILERS, d.MUSIC_VOLUME, d.SPOTLIGHT_ORDER, d.BATTERY_SAVER, d.REFRESH_POLICY, d.HOME_MODE,
        )
    }

    @Test
    fun theSwitchSitsInThemeAndDisplayUnderButtonGuide() {
        assertEquals(SettingsGroup.LOOK, settingsGroupOf(SettingsKeys.HINTS_AUTO_HIDE))
        assertEquals("Controls", settingsSectionOf(SettingsKeys.HINTS_AUTO_HIDE))
    }

    @Test
    fun turnedOffItCountsAsChanged() {
        assertFalse(SettingsKeys.HINTS_AUTO_HIDE in changed(UiSettings()))
        assertTrue(SettingsKeys.HINTS_AUTO_HIDE in changed(UiSettings(buttonGuide = dev.odinportal.lumen.core.settings.ButtonGuide.OFF)))
    }
}
