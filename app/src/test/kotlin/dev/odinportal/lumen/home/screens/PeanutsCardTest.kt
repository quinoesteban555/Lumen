package dev.odinportal.lumen.home.screens

import android.app.Application
import dev.odinportal.lumen.core.library.PeanutsFolder
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.shell.ShellController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Game sources > Peanuts Native: its folder can be changed, and one game's folder chosen by mistake is called out (user, 2026-12-13). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PeanutsCardTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val controller = ShellController(FakeShell(games = emptyList(), scope = scope).deps, startWithOnboarding = false)
    private val peanuts = "content://com.android.externalstorage.documents/tree/primary%3APeanuts"
    private val botw = "content://com.android.externalstorage.documents/tree/primary%3APeanuts%2F01007EF00011E000"

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun theCardSaysWhatTheFolderHolds() {
        assertNull("Peanuts not installed, no folder", peanutsCard(controller, PeanutsFolder.NotSet, installed = false))
        val none = peanutsCard(controller, PeanutsFolder.NotSet, installed = true)!!
        assertEquals("Choose folder", none.action)
        assertTrue(none.optional)

        val one = peanutsCard(controller, PeanutsFolder.OneGame(botw), installed = true)!!
        assertEquals("One game only", one.missingWord)
        assertEquals("Change folder", one.action)
        assertFalse(one.ready)
        assertTrue(one.about.endsWith("Choose the Peanuts folder to find them all."))

        val all = peanutsCard(controller, PeanutsFolder.Builds(peanuts, 2), installed = true)!!
        assertTrue(all.ready)
        assertEquals("2 games", all.readyWord)

        assertEquals("Access lost", peanutsCard(controller, PeanutsFolder.AccessLost, installed = false)!!.missingWord)
    }
}
