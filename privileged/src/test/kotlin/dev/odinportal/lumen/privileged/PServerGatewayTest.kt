package dev.odinportal.lumen.privileged

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PServerGatewayTest {
    private val transport = FakeTransport()
    private val cache = MemoryCache()

    private fun gateway(fingerprint: String = "ayn/odin3/1", timeoutMillis: Long = 1_000) = PServerGateway(
        transport = transport,
        probeCache = cache,
        fingerprint = fingerprint,
        worker = Executor { it.run() },
        bounded = BoundedCaller("test-pserver-call", timeoutMillis),
        ownPackage = "dev.odinportal.lumen.home",
        clock = { 9L },
    )

    @Test
    fun successfulProbeConnectsAndIsCachedPerFingerprint() {
        val gateway = gateway()
        gateway.start()
        assertEquals(PrivilegedState.Connected(PServerGateway.SERVICE_INFO), gateway.state.value)
        assertEquals(PServerProbeResult.AVAILABLE, cache.entries["ayn/odin3/1"])
        assertEquals(listOf(PServerReadCommand.of(SnapshotKey.SCREEN_BRIGHTNESS).text), transport.commands)
    }

    @Test
    fun freezeResolvesTheAppsUidThenWritesTheFreezeNode() = runBlocking {
        val gateway = gateway()
        gateway.start()
        assertTrue(gateway.freezesNativeChildren)
        transport.execOutput = { text -> if (text.startsWith("stat")) "10113\n" else "1\n" }

        val result = gateway.freezeApp("app.gamenative")

        assertEquals(FreezeResult.Done(1), result)
        assertEquals(
            listOf(
                AppCgroupFreeze.resolveCommand("app.gamenative"),
                AppCgroupFreeze.freezeCommand("10113", freeze = true),
            ),
            transport.execCommands,
        )
    }

    @Test
    fun freezeOfAnAppWithNoRunningProcessSaysNotRunning() = runBlocking {
        val gateway = gateway()
        gateway.start()
        transport.execOutput = { "" } // not installed -> no uid

        assertEquals(FreezeResult.NotRunning, gateway.freezeApp("app.gamenative"))
        assertEquals(listOf(AppCgroupFreeze.resolveCommand("app.gamenative")), transport.execCommands)
    }

    @Test
    fun freezeRefusesLumenAndWontEvenResolve() = runBlocking {
        val gateway = gateway()
        gateway.start()

        assertEquals(FreezeResult.Refused, gateway.freezeApp("dev.odinportal.lumen.home"))
        assertTrue(transport.execCommands.isEmpty())
    }

    @Test
    fun aDisconnectedPServerCannotFreeze() = runBlocking {
        transport.present = false
        val gateway = gateway()
        gateway.start()

        assertTrue(gateway.freezeApp("app.gamenative") is FreezeResult.Unavailable)
        assertFalse(gateway.freezesNativeChildren)
    }

    @Test
    fun absentServiceIsNotInstalledAndNeverExecutes() {
        transport.present = false
        val gateway = gateway()
        gateway.start()
        assertEquals(PrivilegedState.NotInstalled, gateway.state.value)
        assertNull(cache.entries["ayn/odin3/1"])
        assertTrue(transport.commands.isEmpty())
    }

    @Test
    fun failedProbeIsNotCachedAndIsRetriedOnTheNextStart() {
        transport.present = false
        val gateway = gateway()
        gateway.start()
        assertEquals(PrivilegedState.NotInstalled, gateway.state.value)

        transport.present = true
        gateway.reconnect()

        assertEquals(PrivilegedState.Connected(PServerGateway.SERVICE_INFO), gateway.state.value)
        assertEquals(PServerProbeResult.AVAILABLE, cache.entries["ayn/odin3/1"])
    }

    @Test
    fun failureCachedByAnOlderVersionIsProbedAgain() {
        cache.entries["ayn/odin3/1"] = PServerProbeResult.READ_FAILED
        val gateway = gateway()
        gateway.start()
        assertEquals(PrivilegedState.Connected(PServerGateway.SERVICE_INFO), gateway.state.value)
        assertEquals(listOf(PServerReadCommand.of(SnapshotKey.SCREEN_BRIGHTNESS).text), transport.commands)
    }

    @Test
    fun cachedPassOnlyConfirmsPresenceUntilTheCacheIsCleared() {
        val first = gateway()
        first.start()
        transport.commands.clear()

        val second = gateway()
        second.start()
        assertEquals(PrivilegedState.Connected(PServerGateway.SERVICE_INFO), second.state.value)
        assertTrue(transport.commands.isEmpty())

        second.clearProbeCache()
        assertNull(cache.entries["ayn/odin3/1"])
        second.reconnect()
        assertEquals(listOf(PServerReadCommand.of(SnapshotKey.SCREEN_BRIGHTNESS).text), transport.commands)
    }

    @Test
    fun nonNumericProbeOutputFails() {
        transport.output = { "sh: settings: not found" }
        val gateway = gateway()
        gateway.start()
        assertTrue(gateway.state.value is PrivilegedState.Failed)
        assertNull(cache.entries["ayn/odin3/1"])
    }

    @Test
    fun hungProbeTimesOutInsteadOfBlocking() {
        val release = CountDownLatch(1)
        transport.output = {
            release.await()
            "128"
        }
        val gateway = gateway(timeoutMillis = 100)
        gateway.start()
        release.countDown()
        assertTrue(gateway.state.value is PrivilegedState.Failed)
        assertNull(cache.entries["ayn/odin3/1"])
    }

    @Test
    fun readSnapshotRunsOnlyTheAllowlistedCommands() = runBlocking {
        val gateway = gateway()
        gateway.start()
        transport.commands.clear()
        val snapshot = gateway.readSnapshot()!!
        assertEquals(SnapshotKey.entries.map { PServerReadCommand.of(it).text }, transport.commands)
        assertEquals(SnapshotKey.entries.toSet(), snapshot.values.keys)
        assertEquals(9L, snapshot.capturedAtMillis)
    }

    @Test
    fun hungReadFailsTheBackend() = runBlocking {
        val gateway = gateway(timeoutMillis = 100)
        gateway.start()
        val release = CountDownLatch(1)
        transport.output = {
            release.await()
            "1"
        }
        val result = gateway.readSnapshotResult()
        release.countDown()
        assertTrue(result is SnapshotResult.Failed && result.failure is PrivilegedFailure.TimedOut)
        assertTrue(gateway.state.value is PrivilegedState.Failed)
    }

    @Test
    fun compositeFallsBackWhenPServerIsAbsent() = runBlocking {
        transport.present = false
        val fallback = FakeGateway()
        val composite = CompositeGateway(
            primary = gateway(),
            fallback = fallback,
            fallbackAvailable = { true },
            appUidReads = { mapOf(SnapshotKey.SCREEN_BRIGHTNESS to AppUidRead.Readable("100")) },
            scope = CoroutineScope(Dispatchers.Unconfined),
            clock = { 3L },
        )
        composite.start()
        assertTrue(fallback.started)
        assertEquals(PrivilegedState.PermissionRequired, composite.state.value)

        composite.requestPermission()
        assertTrue(fallback.permissionRequested)

        val partial = composite.readSnapshot()!!
        assertEquals(mapOf(SnapshotKey.SCREEN_BRIGHTNESS to "100"), partial.values)

        fallback.mutableState.value = PrivilegedState.Connected(ServiceInfo(2000, 1, PrivilegedApi.BACKEND_SHIZUKU, 1))
        assertTrue(composite.state.value is PrivilegedState.Connected)
        val merged = composite.readSnapshot()!!
        assertEquals("100", merged.values[SnapshotKey.SCREEN_BRIGHTNESS])
        assertEquals("fallback", merged.values[SnapshotKey.FAN_MODE])
        composite.stop()
        assertTrue(fallback.stopped)
    }

    @Test
    fun compositeReportsNoneWhenNothingIsAvailable() {
        transport.present = false
        val fallback = FakeGateway()
        val composite = CompositeGateway(
            primary = gateway(),
            fallback = fallback,
            fallbackAvailable = { false },
            appUidReads = { emptyMap() },
            scope = CoroutineScope(Dispatchers.Unconfined),
        )
        composite.start()
        assertEquals(PrivilegedState.NotInstalled, composite.state.value)
        assertTrue(!fallback.started)
    }

    @Test
    fun compositePrefersPServerWhenItsProbePasses() {
        val fallback = FakeGateway()
        val composite = CompositeGateway(
            primary = gateway(),
            fallback = fallback,
            fallbackAvailable = { true },
            appUidReads = { emptyMap() },
            scope = CoroutineScope(Dispatchers.Unconfined),
        )
        composite.start()
        assertEquals(PrivilegedState.Connected(PServerGateway.SERVICE_INFO), composite.state.value)
        assertTrue(!fallback.started)
    }

    @Test
    fun compositeReconnectSwitchesToPServerRegisteredAfterBoot() {
        transport.present = false
        val fallback = FakeGateway()
        val composite = composite(fallback, fallbackAvailable = { true })
        composite.start()
        assertTrue(fallback.started)

        transport.present = true
        composite.reconnect()

        assertEquals(PrivilegedState.Connected(PServerGateway.SERVICE_INFO), composite.state.value)
        assertTrue(composite.activeBackend !== fallback)
        assertTrue(fallback.stopped)
    }

    @Test
    fun compositeReconnectDetectsShizukuInstalledAfterStart() {
        transport.present = false
        var shizukuInstalled = false
        val fallback = FakeGateway()
        val composite = composite(fallback, fallbackAvailable = { shizukuInstalled })
        composite.start()
        assertEquals(PrivilegedState.NotInstalled, composite.state.value)

        shizukuInstalled = true
        composite.reconnect()

        assertTrue(fallback.started)
        assertEquals(PrivilegedState.PermissionRequired, composite.state.value)
    }

    @Test
    fun compositeReconnectRetriesAFailedFallback() {
        transport.present = false
        val fallback = FakeGateway()
        val composite = composite(fallback, fallbackAvailable = { true })
        composite.start()
        fallback.mutableState.value = PrivilegedState.Failed("service died")
        assertTrue(composite.state.value is PrivilegedState.Failed)

        composite.reconnect()

        assertEquals(1, fallback.reconnects)
        assertEquals(PrivilegedState.PermissionRequired, composite.state.value)
    }

    @Test
    fun compositeReconnectKeepsAConnectedPServer() {
        val fallback = FakeGateway()
        val composite = composite(fallback, fallbackAvailable = { true })
        composite.start()
        val checks = transport.presenceChecks

        composite.reconnect()

        assertEquals(PrivilegedState.Connected(PServerGateway.SERVICE_INFO), composite.state.value)
        assertEquals(checks, transport.presenceChecks)
        assertTrue(!fallback.started)
    }

    @Test
    fun compositeReconnectStartsAStoppedComposite() {
        val composite = composite(FakeGateway(), fallbackAvailable = { true })

        composite.reconnect()

        assertEquals(PrivilegedState.Connected(PServerGateway.SERVICE_INFO), composite.state.value)
    }

    @Test
    fun pserverFreezesAnAppThroughTheCgroupFreezer() = runBlocking {
        val gateway = gateway()
        gateway.start()
        transport.execOutput = { text -> if (text.startsWith("stat")) "10200\n" else "1\n" }
        assertEquals(FreezeResult.Done(1), gateway.freezeApp("com.retroarch"))
        assertEquals(
            listOf(
                AppCgroupFreeze.resolveCommand("com.retroarch"),
                AppCgroupFreeze.freezeCommand("10200", freeze = true),
            ),
            transport.execCommands,
        )
    }

    @Test
    fun compositeFreezesThroughPServerCgroupWhenItIsActive() = runBlocking {
        val fallback = FakeGateway()
        val composite = composite(fallback, fallbackAvailable = { true })
        composite.start() // PServer probe passes -> active, connected
        assertTrue(composite.freezesNativeChildren)
        transport.execOutput = { text -> if (text.startsWith("stat")) "10200\n" else "1\n" }

        assertEquals(FreezeResult.Done(1), composite.freezeApp("com.retroarch"))
        // PServer's root cgroup freezer handled it (native children too); Shizuku was never asked to freeze
        assertTrue(fallback.freezeRequests.isEmpty())
        assertEquals(
            listOf(
                AppCgroupFreeze.resolveCommand("com.retroarch"),
                AppCgroupFreeze.freezeCommand("10200", freeze = true),
            ),
            transport.execCommands,
        )
    }

    @Test
    fun compositeFreezesThroughPServerWithoutShizuku() = runBlocking {
        val fallback = FakeGateway()
        val composite = composite(fallback, fallbackAvailable = { false })
        composite.start()
        transport.execOutput = { text -> if (text.startsWith("stat")) "10200\n" else "1\n" }

        assertEquals(FreezeResult.Done(1), composite.freezeApp("com.retroarch"))
        assertTrue(!fallback.started)
        assertTrue(fallback.freezeRequests.isEmpty())
    }

    @Test
    fun compositeFreezesThroughShizukuWhenPServerIsAbsent() = runBlocking {
        transport.present = false
        val fallback = FakeGateway()
        val composite = composite(fallback, fallbackAvailable = { true })
        composite.start()
        assertFalse(composite.freezesNativeChildren)
        composite.prepareAppFreeze()
        fallback.mutableState.value = PrivilegedState.Connected(ServiceInfo(2000, 7, PrivilegedApi.BACKEND_SHIZUKU, PrivilegedApi.VERSION))

        // no root cgroup freezer: fall back to Shizuku's am freeze (one Android process)
        assertEquals(FreezeResult.Done(1), composite.freezeApp("com.retroarch"))
        assertEquals(listOf("com.retroarch"), fallback.freezeRequests)
        assertTrue(transport.execCommands.isEmpty())
    }

    @Test
    fun compositeReadsRunStateThroughShizukuBesidePServer() = runBlocking {
        val fallback = FakeGateway()
        val composite = composite(fallback, fallbackAvailable = { true })
        composite.start()
        assertTrue(gateway().readRunState("com.retroarch") is RunStateResult.Unavailable)
        // a first read starts Shizuku beside PServer, as a freeze does
        composite.prepareAppFreeze()
        // not granted yet: no wait, nothing seen
        assertEquals(RunStateResult.Unavailable(PrivilegedState.PermissionRequired), composite.readRunState("com.retroarch"))
        fallback.mutableState.value = PrivilegedState.Connected(ServiceInfo(2000, 7, PrivilegedApi.BACKEND_SHIZUKU, PrivilegedApi.VERSION))
        assertEquals(RunStateResult.Seen(PackageRunState(true, true, false)), composite.readRunState("com.retroarch"))
        assertTrue(fallback.started)
        assertEquals(listOf("com.retroarch", "com.retroarch"), fallback.runStateRequests)
    }

    @Test
    fun compositeWithoutShizukuCantReadRunState() = runBlocking {
        val fallback = FakeGateway()
        val composite = composite(fallback, fallbackAvailable = { false })
        composite.start()
        assertTrue(composite.readRunState("com.retroarch") is RunStateResult.Unavailable)
        assertTrue(fallback.runStateRequests.isEmpty())
    }

    @Test
    fun compositeTurnsTheServiceBackOnThroughShizukuBesidePServer() = runBlocking {
        val fallback = FakeGateway()
        val composite = composite(fallback, fallbackAvailable = { true })
        composite.start()
        assertTrue(gateway().enableOwnAccessibilityService() is AccessibilityEnableResult.Unavailable)
        // Shizuku is started beside PServer; not granted: not waited for, nothing written
        assertEquals(
            AccessibilityEnableResult.Unavailable(PrivilegedState.PermissionRequired),
            composite.enableOwnAccessibilityService(),
        )
        assertTrue(fallback.started)
        fallback.mutableState.value = PrivilegedState.Connected(ServiceInfo(2000, 7, PrivilegedApi.BACKEND_SHIZUKU, PrivilegedApi.VERSION))
        assertEquals(AccessibilityEnableResult.Enabled, composite.enableOwnAccessibilityService())
        assertEquals(2, fallback.accessibilityRequests)
    }

    @Test
    fun compositeWaitsForAShizukuThatIsStillComingUp() = runBlocking {
        val fallback = FakeGateway()
        val composite = composite(fallback, fallbackAvailable = { true })
        composite.start()
        composite.prepareAppFreeze()
        fallback.mutableState.value = PrivilegedState.Connecting
        launch {
            delay(50)
            fallback.mutableState.value = PrivilegedState.Connected(ServiceInfo(2000, 7, PrivilegedApi.BACKEND_SHIZUKU, PrivilegedApi.VERSION))
        }
        assertEquals(AccessibilityEnableResult.Enabled, composite.enableOwnAccessibilityService())
    }

    @Test
    fun compositeWithoutShizukuCantTurnTheServiceOn() = runBlocking {
        val fallback = FakeGateway()
        val composite = composite(fallback, fallbackAvailable = { false })
        composite.start()
        assertTrue(composite.enableOwnAccessibilityService() is AccessibilityEnableResult.Unavailable)
        assertEquals(0, fallback.accessibilityRequests)
        val stopped = composite(FakeGateway(), fallbackAvailable = { true })
        assertEquals(AccessibilityEnableResult.Unavailable(PrivilegedState.NotRunning), stopped.enableOwnAccessibilityService())
    }

    @Test
    fun stoppedCompositeCantFreeze() = runBlocking {
        val composite = composite(FakeGateway(), fallbackAvailable = { true })
        assertEquals(FreezeResult.Unavailable(PrivilegedState.NotRunning), composite.freezeApp("com.retroarch"))
    }

    private fun composite(fallback: FakeGateway, fallbackAvailable: () -> Boolean) = CompositeGateway(
        primary = gateway(),
        fallback = fallback,
        fallbackAvailable = fallbackAvailable,
        appUidReads = { emptyMap() },
        scope = CoroutineScope(Dispatchers.Unconfined),
    )

    @Test
    fun quickSettingsRunTheirFixedCommandsAndReadTheEchoedOne() = runBlocking {
        val gateway = gateway()
        gateway.start()
        transport.execOutput = { text ->
            when (text) {
                DeviceQuickSettings.readCommand() -> "2 4 0.6 120.0 \n"
                DeviceQuickSettings.readMoreCommand() -> "null\n"
                DeviceQuickSettings.readLastCommand() -> "null\n"
                else -> "1\n"
            }
        }

        assertEquals(DeviceTuningValues(2, 4, 6, 120), gateway.deviceTuning())
        assertTrue(gateway.setRadio(QuickRadio.WIFI, on = false))
        assertTrue(gateway.setPerformanceMode(1))
        assertTrue(gateway.setRefreshRate(60))
        assertTrue(gateway.setFanMode(5))
        assertTrue(gateway.setVibration(3))
        assertTrue(gateway.grantQuickSettings())
        assertTrue(gateway.setDeviceSwitch(DeviceSwitch.STICK_LIGHTS, on = false))
        assertTrue(gateway.setDeviceSwitch(DeviceSwitch.NIGHT_LIGHT, on = true))
        assertTrue(gateway.setLightBrightness(7))
        assertTrue(gateway.setDeviceSwitch(DeviceSwitch.GAMEPAD_MOUSE, on = true))
        assertTrue(gateway.setDeviceChoice(DeviceChoice.CONTROLLER_LAYOUT, 0))
        assertTrue(gateway.setDeviceChoice(DeviceChoice.TRIGGER_MODE, 2))
        assertTrue(gateway.setDeviceChoice(DeviceChoice.LIGHT_COLOR, 2))
        assertEquals(
            listOf(
                DeviceQuickSettings.readCommand(),
                DeviceQuickSettings.readMoreCommand(),
                DeviceQuickSettings.readLastCommand(),
                DeviceQuickSettings.readFourthCommand(),
                DeviceQuickSettings.radioCommand(QuickRadio.WIFI, on = false),
                DeviceQuickSettings.performanceModeCommand(1),
                DeviceQuickSettings.refreshRateCommand(60),
                DeviceQuickSettings.fanModeCommand(5),
                DeviceQuickSettings.vibrationCommand(3),
                DeviceQuickSettings.grantCommand("dev.odinportal.lumen.home"),
                "settings put system joystick_light_enabled 0,0; echo 1",
                "settings put secure night_display_activated 1; echo 1",
                "settings put system led_light_brightness_percent 0.7; echo 1",
                "settings put system global_gamepad_to_mouse_mode 1; echo 1",
                "settings put system flip_button_layout 0; echo 1",
                "settings put system trigger_input_mode 2; echo 1",
                "settings put system joystick_led_light_picker_color '#FF2020,#FF2020'; echo 1",
            ),
            transport.execCommands,
        )
    }

    @Test
    fun quickSettingsOutOfRangeOrUnconnectedSendNothing() = runBlocking {
        val gateway = gateway()
        transport.execOutput = { "1\n" }
        // not connected yet
        assertNull(gateway.deviceTuning())
        assertFalse(gateway.setFanMode(4))
        gateway.start()
        assertFalse(gateway.setPerformanceMode(7))
        assertFalse(gateway.setRefreshRate(90))
        assertFalse(gateway.setFanMode(6))
        assertFalse(gateway.setVibration(11))
        assertFalse(gateway.setLightBrightness(0))
        assertFalse(gateway.setLightBrightness(11))
        assertFalse(gateway.setDeviceChoice(DeviceChoice.CONTROLLER_LAYOUT, 2))
        assertFalse(gateway.setDeviceChoice(DeviceChoice.TRIGGER_MODE, 3))
        assertFalse(gateway.setDeviceChoice(DeviceChoice.LIGHT_COLOR, DeviceQuickSettings.LIGHT_COLORS.size))
        assertFalse(gateway.setDeviceChoice(DeviceChoice.LIGHT_COLOR, -1))
        assertEquals(emptyList<String>(), transport.execCommands)
    }

    @Test
    fun theWholeTuningReplyIsReadWithTheDevicesSwitches() = runBlocking {
        val gateway = gateway()
        gateway.start()
        transport.execOutput = { text ->
            when (text) {
                DeviceQuickSettings.readCommand() -> "0 4 0.2 120.0 \n"
                DeviceQuickSettings.readMoreCommand() -> "1,1 0.17 0 1 0 \n"
                else -> "null\n"
            }
        }

        // the last read unanswered: the first nine values still stand
        assertEquals(
            DeviceTuningValues(0, 4, 2, 120, stickLights = true, lightTenths = 2, bypassCharging = false, chargeLimit = true, nightLight = false),
            gateway.deviceTuning(),
        )
    }

    /** The device's real reply to the three reads. */
    @Test
    fun theThreeReadsJoinIntoTheThirteenValueReply() = runBlocking {
        val gateway = gateway()
        gateway.start()
        transport.execOutput = { text ->
            when (text) {
                DeviceQuickSettings.readCommand() -> "0 4 0.2 120.0 \n"
                DeviceQuickSettings.readMoreCommand() -> "1,1 0.17 0 1 null\n"
                DeviceQuickSettings.readLastCommand() -> "1 null null #FF00FFFF,#FF00FFFF \n"
                else -> null
            }
        }

        assertEquals(
            DeviceTuningValues(
                0, 4, 2, 120, stickLights = true, lightTenths = 2, bypassCharging = false, chargeLimit = true, nightLight = null,
                controllerLayout = 1, triggerMode = 2, gamepadMouse = false, lightColor = 1, lightRgb = 0x00FFFF,
            ),
            gateway.deviceTuning(),
        )
        assertEquals(
            listOf(
                DeviceQuickSettings.readCommand(),
                DeviceQuickSettings.readMoreCommand(),
                DeviceQuickSettings.readLastCommand(),
                DeviceQuickSettings.readFourthCommand(),
            ),
            transport.execCommands,
        )
    }

    @Test
    fun theFourReadsJoinIntoTheSeventeenValueReply() = runBlocking {
        val gateway = gateway()
        gateway.start()
        transport.execOutput = { text ->
            when (text) {
                DeviceQuickSettings.readCommand() -> "0 4 0.2 120.0 \n"
                DeviceQuickSettings.readMoreCommand() -> "1,1 0.17 0 1 null\n"
                DeviceQuickSettings.readLastCommand() -> "1 null null #FF00FFFF,#FF00FFFF \n"
                DeviceQuickSettings.readFourthCommand() -> "null null null 0 \n"
                DeviceQuickSettings.vitalsCommand() -> "39700 38200 -366222 3918875 280\n"
                else -> "1\n"
            }
        }

        val tuning = gateway.deviceTuning()!!
        assertEquals(1, tuning.lightColor)
        assertEquals(false, tuning.keepScreenOn)
        assertEquals(false, tuning.monoAudio)
        assertEquals(1, tuning.screenPwm)
        assertEquals(0, tuning.chargingSpeed)
        assertEquals(DeviceVitals(40, 38, 1435, 280), gateway.deviceVitals())
        assertTrue(gateway.takeScreenshot())
        assertTrue(gateway.setDeviceSwitch(DeviceSwitch.MONO_AUDIO, on = true))
        assertTrue(gateway.setDeviceChoice(DeviceChoice.CHARGING_SPEED, 1))
        assertEquals(
            listOf(
                DeviceQuickSettings.vitalsCommand(),
                "input keyevent 120; echo 1",
                "settings put system master_mono 1; echo 1",
                "settings put system charging_limit_power_limit 1; echo 1",
            ),
            transport.execCommands.drop(4),
        )
    }

    /** A failed second read was joined as the word "null": with the last read's four values that parsed as nine, shifted. */
    @Test
    fun aFailedSecondReadKeepsOnlyTheFirstFourValues() = runBlocking {
        val gateway = gateway()
        gateway.start()
        transport.execOutput = { text ->
            when (text) {
                DeviceQuickSettings.readCommand() -> "0 4 0.2 120.0 \n"
                DeviceQuickSettings.readLastCommand() -> "1 0 1 #FF2020\n"
                else -> null
            }
        }

        assertEquals(DeviceTuningValues(0, 4, 2, 120), gateway.deviceTuning())
    }

    @Test
    fun aSwitchThatDoesntEchoOneFails() = runBlocking {
        val gateway = gateway()
        // not connected: nothing is sent
        assertFalse(gateway.setDeviceSwitch(DeviceSwitch.BYPASS_CHARGING, on = true))
        assertEquals(emptyList<String>(), transport.execCommands)
        gateway.start()
        transport.execOutput = { "Error: permission denied\n" }
        assertFalse(gateway.setDeviceSwitch(DeviceSwitch.BYPASS_CHARGING, on = true))
        assertFalse(gateway.setLightBrightness(5))
    }

    @Test
    fun rootCommandsReadBackTheirState() = runBlocking {
        val gateway = gateway()
        assertNull(gateway.perfSample())
        assertFalse(gateway.setAirplaneMode(true))
        assertEquals(emptyList<String>(), transport.execCommands)
        gateway.start()
        transport.execOutput = { text ->
            when (text) {
                DeviceQuickSettings.perfCommand() -> "f000d7fd4 cpu 100 0 50 800 50 0 0 0 0 0 g56 % h967000000 MemTotal: 16 kB MemAvailable: 10 kB\n"
                DeviceQuickSettings.airplaneModeCommand(true) -> "1\n"
                DeviceQuickSettings.AIRPLANE_MODE_READ -> "0\n"
                DeviceQuickSettings.batterySaverCommand(true) -> "0\n"
                DeviceQuickSettings.BATTERY_SAVER_READ -> "null\n"
                DeviceQuickSettings.WIFI_NAME_READ -> "Wifi is connected to \"Home\"\n"
                DeviceQuickSettings.REBOOT_COMMAND -> "1\n"
                else -> ""
            }
        }
        assertEquals(PerfSample(0xd7fd4, 1000, 850, 56, 967_000_000, 16, 10), gateway.perfSample())
        assertTrue(gateway.setAirplaneMode(true))
        assertEquals(false, gateway.airplaneMode())
        // the read-back says it didn't take
        assertFalse(gateway.setBatterySaver(true))
        assertNull(gateway.batterySaver())
        assertEquals("Home", gateway.wifiNetworkName())
        assertTrue(gateway.reboot())
        assertFalse(gateway.shutdown())
    }

    @Test
    fun compositeRoutesRootCommandsOnlyThroughPServer() = runBlocking {
        transport.execOutput = { "1\n" }
        val active = composite(FakeGateway()) { true }
        active.start()
        assertTrue(active.setBatterySaver(true))
        assertEquals(listOf("cmd power set-mode 1;settings get global low_power"), transport.execCommands)
        active.stop()

        transport.execCommands.clear()
        transport.present = false
        val absent = composite(FakeGateway()) { true }
        absent.start()
        assertNull(absent.perfSample())
        assertFalse(absent.setAirplaneMode(true))
        assertNull(absent.batterySaver())
        assertNull(absent.wifiNetworkName())
        assertFalse(absent.reboot())
        assertEquals(emptyList<String>(), transport.execCommands)
        absent.stop()
    }

    @Test
    fun compositeSwitchesOnlyThroughPServer() = runBlocking {
        transport.execOutput = { "1\n" }
        val active = composite(FakeGateway()) { true }
        active.start()
        assertTrue(active.setDeviceSwitch(DeviceSwitch.CHARGE_LIMIT, on = true))
        assertTrue(active.setLightBrightness(10))
        assertEquals(
            listOf("settings put system percent_80_charge_limit 1; echo 1", "settings put system led_light_brightness_percent 1.0; echo 1"),
            transport.execCommands,
        )
        active.stop()

        transport.execCommands.clear()
        transport.present = false
        val absent = composite(FakeGateway()) { true }
        absent.start()
        assertFalse(absent.setDeviceSwitch(DeviceSwitch.CHARGE_LIMIT, on = true))
        assertFalse(absent.setLightBrightness(5))
        assertFalse(absent.setDeviceChoice(DeviceChoice.TRIGGER_MODE, 1))
        assertEquals(emptyList<String>(), transport.execCommands)
        absent.stop()
    }

    private class FakeTransport : PServerTransport {
        var present = true
        var presenceChecks = 0
        var output: (PServerReadCommand) -> String? = { "128\n" }
        var execOutput: (String) -> String? = { null }
        val commands = mutableListOf<String>()
        val execCommands = mutableListOf<String>()

        override fun isServicePresent(): Boolean {
            presenceChecks += 1
            return present
        }
        override fun read(command: PServerReadCommand): String? {
            synchronized(commands) { commands += command.text }
            return output(command)
        }
        override fun exec(command: PServerExecCommand): String? {
            synchronized(execCommands) { execCommands += command.text }
            return execOutput(command.text)
        }
    }

    private class MemoryCache : PServerProbeCache {
        val entries = mutableMapOf<String, PServerProbeResult>()
        override fun read(fingerprint: String) = entries[fingerprint]
        override fun write(fingerprint: String, result: PServerProbeResult) {
            entries[fingerprint] = result
        }

        override fun clear() {
            entries.clear()
        }
    }

    private class FakeGateway : PrivilegedGateway {
        val mutableState = MutableStateFlow<PrivilegedState>(PrivilegedState.NotRunning)
        override val state: StateFlow<PrivilegedState> = mutableState
        var started = false
        var stopped = false
        var permissionRequested = false
        var reconnects = 0
        val freezeRequests = mutableListOf<String>()

        override fun start() {
            started = true
            mutableState.value = PrivilegedState.PermissionRequired
        }

        override fun reconnect() {
            reconnects += 1
            mutableState.value = PrivilegedState.PermissionRequired
        }

        override fun requestPermission() {
            permissionRequested = true
        }

        override suspend fun readSnapshot(): DeviceSnapshot? =
            if (state.value is PrivilegedState.Connected) {
                DeviceSnapshot(SnapshotKey.entries.associateWith { "fallback" }, 1L)
            } else {
                null
            }

        override suspend fun freezeApp(packageName: String): FreezeResult {
            freezeRequests += packageName
            return if (state.value is PrivilegedState.Connected) FreezeResult.Done(1) else FreezeResult.Unavailable(state.value)
        }

        val runStateRequests = mutableListOf<String>()

        override suspend fun readRunState(packageName: String): RunStateResult {
            runStateRequests += packageName
            return if (state.value is PrivilegedState.Connected) {
                RunStateResult.Seen(PackageRunState(hasTask = true, hasAppProcess = true, hasChildProcess = false))
            } else {
                RunStateResult.Unavailable(state.value)
            }
        }

        var accessibilityRequests = 0

        override suspend fun enableOwnAccessibilityService(): AccessibilityEnableResult {
            accessibilityRequests += 1
            return if (state.value is PrivilegedState.Connected) {
                AccessibilityEnableResult.Enabled
            } else {
                AccessibilityEnableResult.Unavailable(state.value)
            }
        }

        override fun stop() {
            stopped = true
        }
    }

    @Test
    fun theFreezeWritesTheAppsUidNodeSoEveryProcessOfTheAppStops() {
        // an app with its game in a second process (Peanuts' :game) has one pid node per process under its uid
        assertEquals(
            "grep -q 'populated 1' /sys/fs/cgroup/uid_10122/cgroup.events 2>/dev/null && " +
                "{ echo 1 > /sys/fs/cgroup/uid_10122/cgroup.freeze; cat /sys/fs/cgroup/uid_10122/cgroup.freeze; }",
            AppCgroupFreeze.freezeCommand("10122", freeze = true),
        )
        assertEquals(
            "[ -f /sys/fs/cgroup/uid_10122/cgroup.freeze ] && echo 0 > /sys/fs/cgroup/uid_10122/cgroup.freeze; " +
                "grep -q 'populated 1' /sys/fs/cgroup/uid_10122/cgroup.events 2>/dev/null && cat /sys/fs/cgroup/uid_10122/cgroup.freeze",
            AppCgroupFreeze.freezeCommand("10122", freeze = false),
        )
    }

    @Test
    fun onlyAnAppsUidIsEverWritten() {
        assertTrue(AppCgroupFreeze.isValidUid("10122"))
        for (bad in listOf("1000", "0", "20000", "10122; reboot", "/uid_10122/pid_5", "")) {
            assertFalse(bad, AppCgroupFreeze.isValidUid(bad))
        }
    }

    @Test
    fun aGameWhoseMainProcessAndroidKilledIsStillThawed() = runBlocking {
        // Peanuts: Android kills the frozen idle main process, the :game process lives on (2026-12-10). The thaw found
        // the node through the main pid, found nothing, and left the game and every later start of the app frozen.
        val gateway = gateway()
        gateway.start()
        transport.execOutput = { text -> if (text.startsWith("stat")) "10122\n" else "0\n" }

        assertEquals(FreezeResult.Done(1), gateway.unfreezeApp("dev.nxnative.android.peanuts"))
        assertEquals(AppCgroupFreeze.freezeCommand("10122", freeze = false), transport.execCommands.last())
    }

    @Test
    fun anAppWithNoProcessLeftIsNotRunningAndNeverFrozen() = runBlocking {
        val gateway = gateway()
        gateway.start()
        // the uid node holds no process: the freeze command writes nothing and prints nothing
        transport.execOutput = { text -> if (text.startsWith("stat")) "10122\n" else "" }

        assertEquals(FreezeResult.NotRunning, gateway.freezeApp("dev.nxnative.android.peanuts"))
        assertEquals(FreezeResult.NotRunning, gateway.unfreezeApp("dev.nxnative.android.peanuts"))
    }

    @Test
    fun aRunningAppsTaskIsReadAsRoot() = runBlocking {
        // with PServer the backend, Resume asked it for GameNative's task and got none, so it sent a new launch that
        // restarted "Launching game..." over the running game (2026-12-10)
        val gateway = gateway()
        gateway.start()
        transport.execOutput = { "3025\n" }

        assertEquals(3025, gateway.taskIdOf("app.gamenative"))
        assertEquals(
            "am stack list | grep -m1 -F ': app.gamenative/' | sed -n 's/^ *taskId=\\([0-9]*\\):.*/\\1/p'",
            transport.execCommands.single(),
        )
    }

    @Test
    fun theGameGameNativeHasOpenIsReadFromItsContainerLinkAsRoot() = runBlocking {
        // GameNative's task doesn't say which game it holds: Play on Persona 5 brought Hades back (2026-12-10)
        val gateway = gateway()
        gateway.start()
        transport.execOutput = { "./xuser-STEAM_1145360\n" }

        assertEquals("STEAM_1145360", gateway.gameNativeContainer())
        assertEquals("readlink /data/data/app.gamenative/files/imagefs/home/xuser", transport.execCommands.single())
    }

    @Test
    fun anOddContainerReplyNamesNoGame() {
        listOf(null, "", "xuser", "./xuser-", "./xuser-STEAM_12;rm", "./xuser-steam_1", "error: no such file").forEach {
            assertNull(it, GameNativeContainer.parse(it))
        }
        assertEquals("GOG_1207658924", GameNativeContainer.parse("/data/x/xuser-GOG_1207658924"))
    }

    @Test
    fun withShizukuSilentTheCompositeReadsTheTaskAsRoot() = runBlocking {
        // Shizuku installed but not answering (the device, 2026-12-10): Resume got no task and relaunched GameNative
        val composite = composite(FakeGateway(), fallbackAvailable = { true })
        composite.start()
        transport.execOutput = { "3025\n" }

        assertEquals(3025, composite.taskIdOf("app.gamenative"))
    }

    @Test
    fun noTaskOrAnOddReplyIsNoTask() = runBlocking {
        val gateway = gateway()
        gateway.start()
        for (reply in listOf("", "\n", "taskId=12", "12; reboot")) {
            transport.execOutput = { reply }
            assertNull(reply, gateway.taskIdOf("app.gamenative"))
        }
        assertNull(gateway.taskIdOf("bad name; reboot"))
    }

    @Test
    fun aUidThatIsNoAppsIsNeverWritten() = runBlocking {
        val gateway = gateway()
        gateway.start()
        transport.execOutput = { text -> if (text.startsWith("stat")) "1000\n" else "1\n" }

        assertTrue(gateway.freezeApp("dev.nxnative.android.peanuts") is FreezeResult.Failed)
        assertEquals(listOf(AppCgroupFreeze.resolveCommand("dev.nxnative.android.peanuts")), transport.execCommands)
    }

}
