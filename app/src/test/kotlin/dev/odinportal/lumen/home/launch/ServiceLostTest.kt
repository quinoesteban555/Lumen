package dev.odinportal.lumen.home.launch

import android.app.Application
import android.content.ComponentName
import android.provider.Settings
import dev.odinportal.lumen.core.settings.UiSettings
import dev.odinportal.lumen.home.shell.ServiceTurnOn
import dev.odinportal.lumen.privileged.AccessibilityEnableResult
import dev.odinportal.lumen.privileged.DeviceSnapshot
import dev.odinportal.lumen.privileged.PrivilegedGateway
import dev.odinportal.lumen.privileged.PrivilegedState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * D-3/D-4: the accessibility service counts as lost only after it was seen on (and not turned off by the player), is
 * handled once per start, and is turned back on through the privileged backend when there is one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ServiceLostTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val me = ComponentName(app, GameScreenService::class.java).flattenToString()

    private fun setEnabled(on: Boolean) {
        Settings.Secure.putString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, if (on) "other/.Svc:$me" else "other/.Svc")
    }

    private fun cover(gateway: PrivilegedGateway? = null) =
        OverlayLaunchCover(app, MutableStateFlow(UiSettings()), gateway, connectWaitMillis = 0) { false }

    /** Shizuku's side of D-4: writes what the privileged service would (Lumen's service appended) when it may. */
    private inner class FakeGateway(private val reply: AccessibilityEnableResult) : PrivilegedGateway {
        override val state: StateFlow<PrivilegedState> = MutableStateFlow(PrivilegedState.NotRunning)
        var started = false
        var calls = 0
        override fun start() {
            started = true
        }
        override fun requestPermission() = Unit
        override suspend fun readSnapshot(): DeviceSnapshot? = null
        override fun stop() = Unit
        override suspend fun enableOwnAccessibilityService(): AccessibilityEnableResult {
            calls++
            if (reply == AccessibilityEnableResult.Enabled) setEnabled(true)
            return reply
        }
    }

    @Test
    fun neverTurnedOnIsNotLost() {
        setEnabled(false)
        assertFalse(cover().serviceLost())
    }

    @Test
    fun turnedOffAfterItWasOnIsLostUntilAsked() {
        setEnabled(true)
        val cover = cover()
        assertFalse(cover.serviceLost())
        assertTrue(cover.isTurnedOn())

        // Lumen force-stopped: Android drops the service from the enabled list
        setEnabled(false)
        assertTrue(cover.serviceLost())
        cover.serviceLostAsked()
        assertFalse(cover.serviceLost())

        // Lumen started again (a new process): asked again
        assertTrue(cover().serviceLost())
    }

    @Test
    fun turnedOffByThePlayerIsNotLost() {
        setEnabled(true)
        val cover = cover()
        assertTrue(cover.isTurnedOn())
        // the player turns it off in Accessibility while Lumen runs: Android unbinds it
        setEnabled(false)
        ServiceMemory(app).turnedOff()
        assertFalse(cover.serviceLost())
        assertFalse(cover().serviceLost())
        // turned on again, then lost to a force-stop: lost again
        setEnabled(true)
        assertTrue(cover.isTurnedOn())
        setEnabled(false)
        assertTrue(cover().serviceLost())
    }

    @Test
    fun turnOnGoesThroughThePrivilegedBackend() = runBlocking {
        setEnabled(true)
        cover().isTurnedOn()
        setEnabled(false)
        val gateway = FakeGateway(AccessibilityEnableResult.Enabled)
        val cover = cover(gateway)
        assertTrue(cover.mayTurnOnItself())
        assertEquals(ServiceTurnOn.ON, cover.turnOn())
        assertTrue(gateway.started)
        assertEquals(1, gateway.calls)
        assertTrue(cover.isTurnedOn())
        // the other service is still there, first
        val list = Settings.Secure.getString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        assertTrue(list.startsWith("other/.Svc:"))
    }

    @Test
    fun afterAReinstallItIsTurnedOnToo() = runBlocking {
        // a fresh install: never seen on, Android's list without it
        setEnabled(false)
        val cover = cover(FakeGateway(AccessibilityEnableResult.Enabled))
        assertFalse(cover.serviceLost())
        assertEquals(ServiceTurnOn.ON, cover.turnOn())
        assertTrue(cover.isTurnedOn())
    }

    @Test
    fun turnOnFailsWithoutABackendThatCan() = runBlocking {
        setEnabled(false)
        assertFalse(cover().mayTurnOnItself())
        assertEquals(ServiceTurnOn.NO_BACKEND, cover().turnOn())
        for (reply in listOf(
            AccessibilityEnableResult.Unavailable(PrivilegedState.NotInstalled),
            AccessibilityEnableResult.Refused,
            AccessibilityEnableResult.Failed("boom"),
        )) {
            assertEquals(reply.toString(), ServiceTurnOn.NO_BACKEND, cover(FakeGateway(reply)).turnOn())
        }
        // Shizuku waiting for Lumen's permission: asking for it is what helps
        assertEquals(
            ServiceTurnOn.NEEDS_SHIZUKU_PERMISSION,
            cover(FakeGateway(AccessibilityEnableResult.Unavailable(PrivilegedState.PermissionRequired))).turnOn(),
        )
        // a reply of success that didn't put the service in the list isn't believed
        assertEquals(ServiceTurnOn.NO_BACKEND, cover(FakeGateway(AccessibilityEnableResult.AlreadyOn)).turnOn())
    }

    @Test
    fun theServiceClassIsTheOneThePrivilegedServiceWrites() {
        assertEquals(dev.odinportal.lumen.privileged.PrivilegedApi.OWN_ACCESSIBILITY_SERVICE, GameScreenService::class.java.name)
    }
}
