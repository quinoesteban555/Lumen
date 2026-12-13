package dev.odinportal.lumen.home.launch

import dev.odinportal.lumen.privileged.DeviceSnapshot
import dev.odinportal.lumen.privileged.PrivilegedGateway
import dev.odinportal.lumen.privileged.PrivilegedState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeButtonGuardTest {
    private class Root(var protection: Boolean?) : PrivilegedGateway {
        val writes = mutableListOf<Boolean>()
        override val state: StateFlow<PrivilegedState> = MutableStateFlow(PrivilegedState.NotRunning)
        override fun start() = Unit
        override fun stop() = Unit
        override fun reconnect() = Unit
        override fun requestPermission() = Unit
        override suspend fun readSnapshot(): DeviceSnapshot? = null
        override suspend fun odinHomeProtection(): Boolean? = protection
        override suspend fun setHomeButtonProtection(on: Boolean): Boolean? {
            if (protection == null) return null
            writes += on
            protection = on
            return on
        }
    }

    private class Memory : HomeButtonGuard.Store {
        override var turnedOff = false
    }

    @Test
    fun theDevicesProtectionIsOffOnlyWhileTheGameIsInFront() = runTest {
        val root = Root(protection = true)
        val store = Memory()
        val guard = HomeButtonGuard(this, root, store)

        guard.gameInFront(true)
        advanceUntilIdle()
        assertTrue(guard.active)
        assertEquals(false, root.protection)
        assertTrue(store.turnedOff)

        guard.gameInFront(false)
        advanceUntilIdle()
        assertFalse(guard.active)
        assertEquals(true, root.protection)
        assertFalse(store.turnedOff)
    }

    @Test
    fun aProtectionThePlayerTurnedOffIsLeftAlone() = runTest {
        val root = Root(protection = false)
        val guard = HomeButtonGuard(this, root, Memory())
        guard.gameInFront(true)
        guard.gameInFront(false)
        advanceUntilIdle()
        assertFalse(guard.active)
        assertTrue(root.writes.isEmpty())
    }

    @Test
    fun withoutRootNothingChanges() = runTest {
        val guard = HomeButtonGuard(this, Root(protection = null), Memory())
        guard.gameInFront(true)
        advanceUntilIdle()
        assertFalse(guard.active)
    }

    @Test
    fun askedBeforeRootIsThereItIsTakenOverOnceRootConnects() = runTest {
        val root = Root(protection = null)
        val guard = HomeButtonGuard(this, root, Memory())
        guard.gameInFront(true)
        advanceUntilIdle()
        assertFalse(guard.active)
        root.protection = true
        guard.restore()
        advanceUntilIdle()
        assertTrue(guard.active)
        assertEquals(false, root.protection)
    }

    @Test
    fun aTakeoverNeverGivenBackTurnsTheProtectionOffAgainWhenItIsOn() = runTest {
        // written down as taken over, but the protection is on (giving it back at start failed halfway)
        val root = Root(protection = true)
        val store = Memory().apply { turnedOff = true }
        val guard = HomeButtonGuard(this, root, store)
        guard.gameInFront(true)
        advanceUntilIdle()
        assertTrue(guard.active)
        assertEquals(false, root.protection)
        assertTrue(store.turnedOff)
    }

    @Test
    fun aProtectionLeftOffByACrashGoesBackOnAtStart() = runTest {
        val root = Root(protection = false)
        val store = Memory().apply { turnedOff = true }
        HomeButtonGuard(this, root, store).restore()
        advanceUntilIdle()
        assertEquals(true, root.protection)
        assertFalse(store.turnedOff)
    }
}
