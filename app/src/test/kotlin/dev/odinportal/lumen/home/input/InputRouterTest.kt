package dev.odinportal.lumen.home.input

import android.view.KeyEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class InputRouterTest {
    private data class Event(val action: InputAction, val repeat: Boolean, val at: Long)

    private fun TestScope.router(swap: () -> Boolean = { false }, events: MutableList<Event>): InputRouter =
        InputRouter(backgroundScope, swap).also { router ->
            router.sink = InputSink { action, isRepeat -> events += Event(action, isRepeat, testScheduler.currentTime) }
        }

    /**
     * Retroid, AYN (Odin, Thor) and most Android handhelds send the standard gamepad codes; some have no Guide button
     * (BUTTON_MODE). Every action Lumen has comes from those codes alone (Search and Settings by holding Select and
     * Start); Guide stays the system's and the loading-screen service's (double Home does the same in a game).
     */
    @Test
    fun everyActionComesFromStandardGamepadKeysWithoutGuide() {
        val standard = listOf(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2,
            KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_THUMBR, KeyEvent.KEYCODE_BUTTON_THUMBL,
        )
        val held = setOf(InputAction.SEARCH, InputAction.SETTINGS)
        val reached = standard.mapNotNull { ControllerMap.keyToAction(it, swapConfirmBack = false) }.toSet()
        assertEquals(InputAction.entries.toSet() - held, reached)
        assertEquals(null, ControllerMap.keyToAction(KeyEvent.KEYCODE_BUTTON_MODE, swapConfirmBack = false))
        // with A and B swapped (a Nintendo-style layout) both still come from the face buttons
        assertEquals(
            setOf(InputAction.CONFIRM, InputAction.BACK),
            setOf(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B).mapNotNull { ControllerMap.keyToAction(it, swapConfirmBack = true) }.toSet(),
        )
    }

    @Test
    fun mapsControllerAndDpadKeys() {
        val expected = mapOf(
            KeyEvent.KEYCODE_DPAD_UP to InputAction.UP,
            KeyEvent.KEYCODE_DPAD_DOWN to InputAction.DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT to InputAction.LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT to InputAction.RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER to InputAction.CONFIRM,
            KeyEvent.KEYCODE_BUTTON_A to InputAction.CONFIRM,
            KeyEvent.KEYCODE_BUTTON_B to InputAction.BACK,
            KeyEvent.KEYCODE_BACK to InputAction.BACK,
            KeyEvent.KEYCODE_BUTTON_X to InputAction.INFO,
            KeyEvent.KEYCODE_BUTTON_Y to InputAction.ALT,
            KeyEvent.KEYCODE_BUTTON_L1 to InputAction.PREV_TAB,
            KeyEvent.KEYCODE_BUTTON_R1 to InputAction.NEXT_TAB,
            KeyEvent.KEYCODE_BUTTON_START to InputAction.MENU,
            KeyEvent.KEYCODE_BUTTON_SELECT to InputAction.OPTIONS,
        )
        expected.forEach { (keyCode, action) ->
            assertEquals("keyCode $keyCode", action, ControllerMap.keyToAction(keyCode, swapConfirmBack = false))
        }
        assertEquals(null, ControllerMap.keyToAction(KeyEvent.KEYCODE_VOLUME_UP, swapConfirmBack = false))
    }

    @Test
    fun swapExchangesAAndBButKeepsSystemBack() {
        assertEquals(InputAction.BACK, ControllerMap.keyToAction(KeyEvent.KEYCODE_BUTTON_A, swapConfirmBack = true))
        assertEquals(InputAction.CONFIRM, ControllerMap.keyToAction(KeyEvent.KEYCODE_BUTTON_B, swapConfirmBack = true))
        assertEquals(InputAction.BACK, ControllerMap.keyToAction(KeyEvent.KEYCODE_BACK, swapConfirmBack = true))
        assertEquals(FaceButton.B, ControllerMap.confirmButton(swapConfirmBack = true))
        assertEquals(FaceButton.A, ControllerMap.confirmButton(swapConfirmBack = false))
    }

    @Test
    fun theSystemKeyboardsOwnKeysAreLeftForTheTextField() {
        assertTrue(ControllerMap.isFromSoftKeyboard(KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE))
        assertFalse("a controller's button", ControllerMap.isFromSoftKeyboard(0))
        assertFalse("a navigation-bar key", ControllerMap.isFromSoftKeyboard(KeyEvent.FLAG_VIRTUAL_HARD_KEY or KeyEvent.FLAG_FROM_SYSTEM))
    }

    @Test
    fun unmappedKeysAreNotConsumed() = runTest {
        val events = mutableListOf<Event>()
        val router = router(events = events)
        assertFalse(router.onKeyDown(KeyEvent.KEYCODE_VOLUME_DOWN))
        assertTrue(router.onKeyDown(KeyEvent.KEYCODE_BUTTON_A))
        assertEquals(listOf(InputAction.CONFIRM), events.map { it.action })
    }

    @Test
    fun systemAutoRepeatIsIgnored() = runTest {
        val events = mutableListOf<Event>()
        val router = router(events = events)
        router.onKeyDown(KeyEvent.KEYCODE_BUTTON_A, repeatCount = 0)
        router.onKeyDown(KeyEvent.KEYCODE_BUTTON_A, repeatCount = 1)
        router.onKeyDown(KeyEvent.KEYCODE_BUTTON_A, repeatCount = 2)
        assertEquals(1, events.size)
    }

    @Test
    fun heldDpadRepeatsAfterInitialDelayAndAccelerates() = runTest {
        val events = mutableListOf<Event>()
        val router = router(events = events)
        router.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(listOf(Event(InputAction.RIGHT, false, 0)), events)

        advanceTimeBy(249)
        runCurrent()
        assertEquals(1, events.size)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(Event(InputAction.RIGHT, true, 250), events.last())

        advanceTimeBy(2_000)
        runCurrent()
        val repeatTimes = events.filter { it.repeat }.map { it.at }
        val intervals = repeatTimes.zipWithNext { a, b -> b - a }
        assertTrue("expected several repeats, got $intervals", intervals.size > 10)
        assertTrue("intervals must not grow: $intervals", intervals.zipWithNext().all { (a, b) -> b <= a })
        assertTrue("first interval ${intervals.first()}", intervals.first() == RepeatPolicy().startIntervalMillis)
        assertTrue("floor reached: $intervals", intervals.last() == RepeatPolicy().minIntervalMillis)

        router.onKeyUp(KeyEvent.KEYCODE_DPAD_RIGHT)
        val countAtRelease = events.size
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(countAtRelease, events.size)
    }

    @Test
    fun stickUsesDeadzoneHysteresisAndRepeat() = runTest {
        val events = mutableListOf<Event>()
        val router = router(events = events)

        router.onStick(0.3f, 0.1f)
        assertTrue(events.isEmpty())

        router.onStick(0.8f, 0.2f)
        assertEquals(listOf(InputAction.RIGHT), events.map { it.action })

        router.onStick(0.4f, 0.1f)
        assertEquals("still engaged above the release threshold", 1, events.size)

        advanceTimeBy(250)
        runCurrent()
        assertEquals(Event(InputAction.RIGHT, true, 250), events.last())

        router.onStick(0.1f, 0.0f)
        val countAtCenter = events.size
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(countAtCenter, events.size)

        router.onStick(0.0f, -0.9f)
        assertEquals(InputAction.UP, events.last().action)
    }

    /** A Bluetooth pad that drops mid-hold never sends the key-up: the repeat must stop when the device goes. */
    @Test
    fun aControllerDisconnectingMidHoldStopsTheRepeat() = runTest {
        val events = mutableListOf<Event>()
        val router = router(events = events)
        val disconnects = ControllerDisconnects(router::reset)
        router.onKeyDown(KeyEvent.KEYCODE_DPAD_DOWN)
        advanceTimeBy(400)
        runCurrent()
        assertTrue(events.any { it.repeat })

        disconnects.onInputDeviceRemoved(5)
        val before = events.size
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(before, events.size)
    }

    @Test
    fun releaseOfOtherKeyDoesNotStopHeldDirection() = runTest {
        val events = mutableListOf<Event>()
        val router = router(events = events)
        router.onKeyDown(KeyEvent.KEYCODE_DPAD_DOWN)
        router.onKeyDown(KeyEvent.KEYCODE_BUTTON_A)
        router.onKeyUp(KeyEvent.KEYCODE_BUTTON_A)
        advanceTimeBy(250)
        runCurrent()
        assertEquals(Event(InputAction.DOWN, true, 250), events.last())
        router.reset()
    }

    @Test
    fun heldDpadResumesAfterAStickFlickIsReleased() = runTest {
        val events = mutableListOf<Event>()
        val router = router(events = events)
        router.onKeyDown(KeyEvent.KEYCODE_DPAD_LEFT)
        advanceTimeBy(100)
        router.onStick(0.9f, 0f)
        router.onStick(0f, 0f)
        assertEquals(listOf(InputAction.LEFT, InputAction.RIGHT), events.map { it.action })

        advanceTimeBy(250)
        runCurrent()
        assertEquals(Event(InputAction.LEFT, true, 350), events.last())

        advanceTimeBy(1_000)
        runCurrent()
        assertTrue(events.drop(2).all { it.action == InputAction.LEFT && it.repeat })
        router.reset()
    }

    @Test
    fun releasingATappedKeyDoesNotStopAHeldStick() = runTest {
        val events = mutableListOf<Event>()
        val router = router(events = events)
        router.onStick(0.9f, 0f)
        router.onKeyDown(KeyEvent.KEYCODE_DPAD_UP)
        router.onKeyUp(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(listOf(InputAction.RIGHT, InputAction.UP), events.map { it.action })

        advanceTimeBy(250)
        runCurrent()
        assertEquals(Event(InputAction.RIGHT, true, 250), events.last())
        router.reset()
    }

    @Test
    fun releasingTheOlderSourceKeepsTheNewerRepeating() = runTest {
        val events = mutableListOf<Event>()
        val router = router(events = events)
        router.onKeyDown(KeyEvent.KEYCODE_DPAD_LEFT)
        router.onStick(0f, 0.9f)
        advanceTimeBy(200)
        router.onKeyUp(KeyEvent.KEYCODE_DPAD_LEFT)
        advanceTimeBy(50)
        runCurrent()
        assertEquals(Event(InputAction.DOWN, true, 250), events.last())

        router.onStick(0f, 0f)
        val countAtRelease = events.size
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(countAtRelease, events.size)
    }

    @Test
    fun hatAndStickAreTrackedSeparately() = runTest {
        val events = mutableListOf<Event>()
        val router = router(events = events)
        router.onHat(0f, -1f)
        router.onStick(-0.9f, 0f)
        router.onStick(0f, 0f)
        advanceTimeBy(250)
        runCurrent()
        assertEquals(Event(InputAction.UP, true, 250), events.last())

        router.onHat(0f, 0f)
        val countAtRelease = events.size
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(countAtRelease, events.size)
    }

    @Test
    fun swallowedDirectionsStayQuietUntilReleased() = runTest {
        val events = mutableListOf<Event>()
        val router = router(events = events)
        router.onStick(0.9f, 0f)
        router.onKeyDown(KeyEvent.KEYCODE_DPAD_DOWN)
        events.clear()

        router.swallowHeld()
        router.onStick(0.95f, 0f)
        router.onStick(0f, 0.95f)
        router.onKeyDown(KeyEvent.KEYCODE_DPAD_DOWN, repeatCount = 1)
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue("no input while still held: $events", events.isEmpty())

        router.onStick(0f, 0f)
        router.onKeyUp(KeyEvent.KEYCODE_DPAD_DOWN)
        router.onStick(0.9f, 0f)
        router.onKeyDown(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(listOf(InputAction.RIGHT, InputAction.DOWN), events.map { it.action })
        router.reset()
    }

    @Test
    fun viewPressedIsOptionsAndHeldIsSearch() = runTest {
        val events = mutableListOf<Event>()
        val router = router(events = events)
        router.onKeyDown(KeyEvent.KEYCODE_BUTTON_SELECT)
        advanceTimeBy(200)
        router.onKeyUp(KeyEvent.KEYCODE_BUTTON_SELECT)
        assertEquals(listOf(InputAction.OPTIONS), events.map { it.action })

        router.onKeyDown(KeyEvent.KEYCODE_BUTTON_SELECT)
        advanceTimeBy(501)
        router.onKeyUp(KeyEvent.KEYCODE_BUTTON_SELECT)
        runCurrent()
        assertEquals(listOf(InputAction.OPTIONS, InputAction.SEARCH), events.map { it.action })
    }

    @Test
    fun startPressedOpensTheMenuAndHeldOpensSettings() = runTest {
        val events = mutableListOf<Event>()
        val router = router(events = events)
        router.onKeyDown(KeyEvent.KEYCODE_BUTTON_START)
        advanceTimeBy(150)
        router.onKeyUp(KeyEvent.KEYCODE_BUTTON_START)
        assertEquals(listOf(InputAction.MENU), events.map { it.action })

        router.onKeyDown(KeyEvent.KEYCODE_BUTTON_START)
        advanceTimeBy(501)
        router.onKeyUp(KeyEvent.KEYCODE_BUTTON_START)
        runCurrent()
        assertEquals(listOf(InputAction.MENU, InputAction.SETTINGS), events.map { it.action })
    }

    @Test
    fun aHeldViewIsNotEndedByStart() = runTest {
        val events = mutableListOf<Event>()
        val router = router(events = events)
        router.onKeyDown(KeyEvent.KEYCODE_BUTTON_SELECT)
        router.onKeyUp(KeyEvent.KEYCODE_BUTTON_START)
        advanceTimeBy(501)
        runCurrent()
        assertEquals(listOf(InputAction.SEARCH), events.map { it.action })
    }

    @Test
    fun analogTriggersFireOncePerPull() = runTest {
        val events = mutableListOf<Event>()
        val router = router(events = events)
        router.onTriggers(0f, 0.7f)
        router.onTriggers(0f, 0.9f)
        router.onTriggers(0f, 0.5f)
        router.onTriggers(0f, 0.1f)
        router.onTriggers(0.8f, 0.8f)
        assertEquals(listOf(InputAction.NEXT_FILTER, InputAction.PREV_FILTER, InputAction.NEXT_FILTER), events.map { it.action })
    }
}
