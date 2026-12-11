package dev.odinportal.lumen.home.shell

import android.app.Application
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import dev.odinportal.lumen.home.screens.SettingsGroup
import dev.odinportal.lumen.home.screens.SettingsKeys
import dev.odinportal.lumen.home.screens.settingsGroupOf
import dev.odinportal.lumen.home.screens.settingsSectionOf
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar

/** The top bar's clock in 24-hour or 12-hour time, or as Android has it (user, 2026-12-05: "add function 24 hours"). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en-rUS")
class ClockFormatTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val afternoon = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 5, 13, 45) }.time

    @Test
    fun twentyFourHourAndTwelveHourWhateverAndroidSays() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "12")
        assertEquals("13:45", clockFormat(context, use24Hour = true).format(afternoon))
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
        assertEquals("1:45 PM", clockFormat(context, use24Hour = false).format(afternoon).replace(' ', ' '))
    }

    @Test
    fun unsetFollowsAndroid() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
        assertEquals("13:45", clockFormat(context, use24Hour = null).format(afternoon))
    }

    @Test
    fun theSwitchSitsInLookUnderTopBar() {
        assertEquals(SettingsGroup.START_UP, settingsGroupOf(SettingsKeys.CLOCK_24_HOUR))
        assertEquals("Top bar", settingsSectionOf(SettingsKeys.CLOCK_24_HOUR))
        assertEquals("Top bar", settingsSectionOf("battery_percent"))
    }
}
