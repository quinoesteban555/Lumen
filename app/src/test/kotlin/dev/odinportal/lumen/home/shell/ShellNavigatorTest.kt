package dev.odinportal.lumen.home.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellNavigatorTest {
    @Test
    fun startsAtHomeAndBackAtRootIsRefused() {
        val navigator = ShellNavigator()
        assertEquals(Destination.Home, navigator.current.destination)
        assertFalse(navigator.back())
        assertEquals(1, navigator.depth)
    }

    @Test
    fun pushAndPopFollowAnExplicitStack() {
        val navigator = ShellNavigator()
        navigator.navigate(Destination.Capabilities)
        navigator.navigate(Destination.Details("g1"))
        assertEquals(
            listOf(Destination.Home, Destination.Capabilities, Destination.Details("g1")),
            navigator.backStack.map { it.destination },
        )
        assertTrue(navigator.back())
        assertEquals(Destination.Capabilities, navigator.current.destination)
        assertTrue(navigator.back())
        assertEquals(Destination.Home, navigator.current.destination)
    }

    @Test
    fun navigatingToTheCurrentDestinationIsANoOp() {
        val navigator = ShellNavigator()
        navigator.navigate(Destination.Settings)
        navigator.navigate(Destination.Settings)
        assertEquals(2, navigator.depth)
    }

    @Test
    fun navigatingToADestinationInTheStackPopsBackToIt() {
        val navigator = ShellNavigator()
        val home = navigator.current
        navigator.navigate(Destination.Capabilities)
        navigator.navigate(Destination.Settings)
        navigator.navigate(Destination.Home)
        assertEquals(1, navigator.depth)
        assertSame(home, navigator.current)
    }

    @Test
    fun focusIsRestoredPerDestinationEntry() {
        val navigator = ShellNavigator()
        val home = navigator.current
        navigator.rememberFocus(home, "tile:g2")

        navigator.navigate(Destination.Capabilities)
        val library = navigator.current
        assertNull(library.focusKey)
        navigator.rememberFocus(library, "cover:g5")

        navigator.navigate(Destination.Details("g5"))
        navigator.back()
        assertSame(library, navigator.current)
        assertEquals("cover:g5", navigator.current.focusKey)

        navigator.back()
        assertSame(home, navigator.current)
        assertEquals("tile:g2", navigator.current.focusKey)
    }

    @Test
    fun reopenedDestinationGetsAFreshEntry() {
        val navigator = ShellNavigator()
        navigator.navigate(Destination.Capabilities)
        navigator.rememberFocus(navigator.current, "cover:g1")
        navigator.back()
        navigator.navigate(Destination.Capabilities)
        assertNull(navigator.current.focusKey)
    }

    @Test
    fun popToRootReturnsHome() {
        val navigator = ShellNavigator()
        navigator.navigate(Destination.Settings)
        navigator.navigate(Destination.About)
        navigator.popToRoot()
        assertEquals(Destination.Home, navigator.current.destination)
        assertEquals(1, navigator.depth)
    }

    @Test
    fun anEntryIsOnTopOnlyWhileNothingCoversIt() {
        val navigator = ShellNavigator()
        val home = navigator.current
        navigator.navigate(Destination.Settings)
        assertEquals(false, home.onTop)
        assertEquals(true, navigator.current.onTop)
        navigator.navigate(Destination.About)
        navigator.popToRoot()
        assertEquals(true, home.onTop)
        navigator.navigate(Destination.Settings)
        navigator.back()
        assertEquals(true, home.onTop)
    }
}
