package dev.odinportal.lumen.privileged

import android.content.Context
import android.os.Build
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

internal enum class PServerProbeResult { AVAILABLE, SERVICE_ABSENT, READ_FAILED, TIMED_OUT }

internal interface PServerProbeCache {
    fun read(fingerprint: String): PServerProbeResult?
    fun write(fingerprint: String, result: PServerProbeResult)
    fun clear()
}

internal class SharedPreferencesProbeCache(private val context: Context) : PServerProbeCache {
    private val preferences by lazy { context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE) }

    override fun read(fingerprint: String): PServerProbeResult? {
        if (preferences.getString(KEY_FINGERPRINT, null) != fingerprint) return null
        val stored = preferences.getString(KEY_RESULT, null) ?: return null
        return PServerProbeResult.entries.firstOrNull { it.name == stored }
    }

    override fun write(fingerprint: String, result: PServerProbeResult) {
        preferences.edit()
            .putString(KEY_FINGERPRINT, fingerprint)
            .putString(KEY_RESULT, result.name)
            .apply()
    }

    override fun clear() {
        preferences.edit()
            .remove(KEY_FINGERPRINT)
            .remove(KEY_RESULT)
            .apply()
    }

    private companion object {
        const val PREFERENCES_NAME = "lumen_privileged_probe"
        const val KEY_FINGERPRINT = "pserver.fingerprint"
        const val KEY_RESULT = "pserver.result"
    }
}

/**
 * Tier 1 backend through AYN's stock PServer. Probed on a background thread; only a passing probe is cached per firmware
 * fingerprint, so a failure (e.g. PServer not registered yet at boot) is probed again on the next [start]. Every transact
 * is bounded. As root it can freeze a game's whole process subtree through the kernel cgroup-v2 freezer (ADR-0021,
 * [AppCgroupFreeze]) — the only way to stop GameNative's native children — so it overrides [freezeApp]; the command never
 * carries text derived from a package name (the name is used only to read the app's uid, which is then validated
 * to integers before any write, SECURITY.md principle 7).
 */
class PServerGateway internal constructor(
    private val transport: PServerTransport,
    private val probeCache: PServerProbeCache,
    private val fingerprint: String,
    private val worker: Executor,
    private val bounded: BoundedCaller,
    private val ownPackage: String,
    private val clock: () -> Long = System::currentTimeMillis,
) : PrivilegedGateway {

    constructor(context: Context) : this(
        transport = BinderPServerTransport(),
        probeCache = SharedPreferencesProbeCache(context.applicationContext),
        fingerprint = Build.FINGERPRINT,
        worker = Executors.newSingleThreadExecutor(daemonThreads("lumen-pserver-probe")),
        bounded = BoundedCaller("lumen-pserver-call", CALL_TIMEOUT_MILLIS),
        ownPackage = context.applicationContext.packageName,
    )

    private val lock = Any()
    private val mutableState = MutableStateFlow<PrivilegedState>(PrivilegedState.NotRunning)
    override val state: StateFlow<PrivilegedState> = mutableState.asStateFlow()

    private var started = false
    private var generation = 0

    override fun start() {
        val probeGeneration = synchronized(lock) {
            if (started) return
            started = true
            generation += 1
            mutableState.value = PrivilegedState.Connecting
            generation
        }
        worker.execute { resolve(probeGeneration) }
    }

    override fun requestPermission() = Unit

    override val freezesNativeChildren: Boolean get() = mutableState.value is PrivilegedState.Connected

    override suspend fun odinHomeProtection(): Boolean? = execValue(PServerExecCommand.readHomeProtection())

    override suspend fun setHomeButtonProtection(on: Boolean): Boolean? = execValue(PServerExecCommand.setHomeProtection(on))

    override suspend fun setRadio(radio: QuickRadio, on: Boolean): Boolean = DeviceQuickSettings.ok(execRaw(PServerExecCommand.radio(radio, on)))

    override suspend fun deviceTuning(): DeviceTuningValues? {
        val first = execRaw(PServerExecCommand.readTuning())?.trim() ?: return null
        // the second half missing (an older reply): the first four values still stand
        // (and never joined as the text "null": with the last read's four values that reads as the nine-value form)
        val more = execRaw(PServerExecCommand.readMoreTuning())?.trim() ?: return DeviceQuickSettings.parse(first)
        val last = execRaw(PServerExecCommand.readLastTuning())?.trim() ?: return DeviceQuickSettings.parse("$first $more") ?: DeviceQuickSettings.parse(first)
        val fourth = execRaw(PServerExecCommand.readFourthTuning())?.trim()
        return fourth?.let { DeviceQuickSettings.parse("$first $more $last $it") }
            ?: DeviceQuickSettings.parse("$first $more $last")
            ?: DeviceQuickSettings.parse("$first $more")
            ?: DeviceQuickSettings.parse(first)
    }

    override suspend fun setPerformanceMode(mode: Int): Boolean = DeviceQuickSettings.ok(execRaw(PServerExecCommand.performanceMode(mode)))

    override suspend fun setRefreshRate(hz: Int): Boolean = DeviceQuickSettings.ok(execRaw(PServerExecCommand.refreshRate(hz)))

    override suspend fun setDeviceSwitch(switch: DeviceSwitch, on: Boolean): Boolean =
        DeviceQuickSettings.ok(execRaw(PServerExecCommand.odinSwitch(switch, on)))

    override suspend fun setLightBrightness(tenths: Int): Boolean = DeviceQuickSettings.ok(execRaw(PServerExecCommand.lightBrightness(tenths)))

    override suspend fun stickLights(): DeviceTuningValues? = DeviceQuickSettings.parseLights(execRaw(PServerExecCommand.readLights()))

    override suspend fun playStickLightFrames(frames: IntArray, enableFirst: Boolean, disableAfter: Boolean): Boolean =
        DeviceQuickSettings.ok(execRaw(PServerExecCommand.lightFrames(frames.toList(), enableFirst, disableAfter)))

    override suspend fun setDeviceChoice(choice: DeviceChoice, value: Int): Boolean =
        DeviceQuickSettings.ok(execRaw(PServerExecCommand.odinChoice(choice, value)))

    override suspend fun deviceVitals(): DeviceVitals? = DeviceQuickSettings.parseVitals(execRaw(PServerExecCommand.readVitals()))

    override suspend fun perfSample(): PerfSample? = DeviceQuickSettings.parsePerf(execRaw(PServerExecCommand.readPerf()))

    override suspend fun setAirplaneMode(on: Boolean): Boolean =
        DeviceQuickSettings.parseFlag(execRaw(PServerExecCommand.airplaneMode(on))) == on

    override suspend fun airplaneMode(): Boolean? = DeviceQuickSettings.parseFlag(execRaw(PServerExecCommand.readAirplaneMode()))

    override suspend fun setBatterySaver(on: Boolean): Boolean =
        DeviceQuickSettings.parseFlag(execRaw(PServerExecCommand.batterySaver(on))) == on

    override suspend fun batterySaver(): Boolean? = DeviceQuickSettings.parseFlag(execRaw(PServerExecCommand.readBatterySaver()))

    override suspend fun wifiNetworkName(): String? = DeviceQuickSettings.parseWifiName(execRaw(PServerExecCommand.readWifiName()))

    override suspend fun reboot(): Boolean = DeviceQuickSettings.ok(execRaw(PServerExecCommand.reboot()))

    override suspend fun shutdown(): Boolean = DeviceQuickSettings.ok(execRaw(PServerExecCommand.shutdown()))

    override suspend fun takeScreenshot(): Boolean = DeviceQuickSettings.ok(execRaw(PServerExecCommand.screenshot()))

    override suspend fun setFanMode(mode: Int): Boolean = DeviceQuickSettings.ok(execRaw(PServerExecCommand.fanMode(mode)))

    override suspend fun setVibration(tenths: Int): Boolean = DeviceQuickSettings.ok(execRaw(PServerExecCommand.vibration(tenths)))

    override suspend fun grantQuickSettings(): Boolean = DeviceQuickSettings.ok(execRaw(PServerExecCommand.grantQuickSettings(ownPackage)))

    /** The command's first line of output; null without a connection, on a failure, or for a refused value. */
    private suspend fun execRaw(command: PServerExecCommand?): String? {
        if (command == null || mutableState.value !is PrivilegedState.Connected) return null
        return withContext(Dispatchers.IO) {
            try {
                bounded.call { transport.exec(command) }
            } catch (failure: PrivilegedFailure) {
                null
            }
        }
    }

    private suspend fun execValue(command: PServerExecCommand): Boolean? {
        if (mutableState.value !is PrivilegedState.Connected) return null
        return withContext(Dispatchers.IO) {
            try {
                HomeButtonProtection.parse(bounded.call { transport.exec(command) })
            } catch (failure: PrivilegedFailure) {
                null
            }
        }
    }

    override suspend fun freezeApp(packageName: String): FreezeResult = cgroupFreeze(packageName, freeze = true)

    override suspend fun unfreezeApp(packageName: String): FreezeResult = cgroupFreeze(packageName, freeze = false)

    /** The package's task, read as root ([AppTaskLookup]); null without a connection or when it has none. */
    override suspend fun taskIdOf(packageName: String): Int? {
        if (!AppFreezePolicy.isValidPackageName(packageName)) return null
        return AppTaskLookup.parse(execRaw(PServerExecCommand.taskOf(packageName)))
    }

    /** GameNative's open game's container, read as root ([GameNativeContainer]); null without a connection. */
    override suspend fun gameNativeContainer(): String? = GameNativeContainer.parse(execRaw(PServerExecCommand.gameNativeContainer()))

    /**
     * Freezes or thaws the package's whole process subtree through the cgroup freezer. The name is validated and used only
     * to read the app's uid; the uid is validated to integers before the write (ADR-0021, [AppCgroupFreeze]).
     */
    private suspend fun cgroupFreeze(packageName: String, freeze: Boolean): FreezeResult {
        val allowed = if (freeze) AppFreezePolicy.mayFreeze(packageName, ownPackage) else AppFreezePolicy.mayUnfreeze(packageName, ownPackage)
        if (!allowed) return FreezeResult.Refused
        val (callGeneration, currentState) = synchronized(lock) { generation to mutableState.value }
        if (currentState !is PrivilegedState.Connected) return FreezeResult.Unavailable(currentState)
        return withContext(Dispatchers.IO) {
            try {
                val uid = bounded.call { transport.exec(PServerExecCommand.resolveCgroup(packageName)) }?.trim().orEmpty()
                if (uid.isEmpty()) return@withContext FreezeResult.NotRunning
                if (!AppCgroupFreeze.isValidUid(uid)) return@withContext FreezeResult.Failed("unexpected uid")
                val reply = bounded.call { transport.exec(PServerExecCommand.freeze(uid, freeze)) }
                when {
                    AppCgroupFreeze.notRunning(reply) -> FreezeResult.NotRunning
                    AppCgroupFreeze.tookEffect(reply, freeze) -> FreezeResult.Done(1)
                    else -> FreezeResult.Failed("cgroup.freeze did not take")
                }
            } catch (failure: PrivilegedFailure) {
                if (failure is PrivilegedFailure.TimedOut || failure is PrivilegedFailure.StillHung) {
                    synchronized(lock) {
                        if (callGeneration == generation) mutableState.value = PrivilegedState.Failed("PServer freeze hung: ${failure.message}")
                    }
                }
                FreezeResult.Failed(failure.message ?: "PServer freeze failed")
            }
        }
    }

    override suspend fun readSnapshot(): DeviceSnapshot? =
        (readSnapshotResult() as? SnapshotResult.Success)?.snapshot

    override suspend fun readSnapshotResult(): SnapshotResult {
        val (readGeneration, currentState) = synchronized(lock) { generation to mutableState.value }
        if (currentState !is PrivilegedState.Connected) return SnapshotResult.Unavailable(currentState)
        return withContext(Dispatchers.IO) {
            try {
                val values = SnapshotKey.entries.associateWith { key ->
                    SnapshotValues.decode(bounded.call { transport.read(PServerReadCommand.of(key)) })
                }
                SnapshotResult.Success(DeviceSnapshot(values, clock()))
            } catch (failure: PrivilegedFailure) {
                if (failure is PrivilegedFailure.TimedOut || failure is PrivilegedFailure.StillHung) {
                    synchronized(lock) {
                        if (readGeneration == generation) {
                            mutableState.value = PrivilegedState.Failed("PServer call hung: ${failure.message}")
                        }
                    }
                }
                SnapshotResult.Failed(failure)
            }
        }
    }

    override fun stop() {
        synchronized(lock) {
            if (!started) return
            started = false
            generation += 1
            mutableState.value = PrivilegedState.NotRunning
        }
    }

    /** Forgets a passing probe so the next [start] probes PServer again. */
    fun clearProbeCache() {
        probeCache.clear()
    }

    private fun resolve(probeGeneration: Int) {
        val next = if (probeCache.read(fingerprint) == PServerProbeResult.AVAILABLE) {
            confirmPresent()
        } else {
            val result = probe()
            if (result == PServerProbeResult.AVAILABLE) probeCache.write(fingerprint, result)
            stateFor(result)
        }
        synchronized(lock) {
            if (probeGeneration == generation) mutableState.value = next
        }
    }

    private fun probe(): PServerProbeResult {
        try {
            if (!bounded.call { transport.isServicePresent() }) return PServerProbeResult.SERVICE_ABSENT
            val raw = bounded.call { transport.read(PServerReadCommand.of(PROBE_KEY)) }
            return if (SnapshotValues.decode(raw)?.toIntOrNull() != null) {
                PServerProbeResult.AVAILABLE
            } else {
                PServerProbeResult.READ_FAILED
            }
        } catch (timeout: PrivilegedFailure.TimedOut) {
            return PServerProbeResult.TIMED_OUT
        } catch (hung: PrivilegedFailure.StillHung) {
            return PServerProbeResult.TIMED_OUT
        } catch (failure: PrivilegedFailure) {
            return PServerProbeResult.READ_FAILED
        }
    }

    private fun confirmPresent(): PrivilegedState = try {
        if (bounded.call { transport.isServicePresent() }) {
            stateFor(PServerProbeResult.AVAILABLE)
        } else {
            PrivilegedState.Failed("PServer passed its probe on this firmware but is not registered now")
        }
    } catch (failure: PrivilegedFailure) {
        PrivilegedState.Failed("PServer lookup failed: ${failure.message}")
    }

    private fun stateFor(result: PServerProbeResult): PrivilegedState = when (result) {
        PServerProbeResult.AVAILABLE -> PrivilegedState.Connected(SERVICE_INFO)
        PServerProbeResult.SERVICE_ABSENT -> PrivilegedState.NotInstalled
        PServerProbeResult.READ_FAILED -> PrivilegedState.Failed("PServer probe read failed")
        PServerProbeResult.TIMED_OUT -> PrivilegedState.Failed("PServer probe timed out")
    }

    internal companion object {
        const val CALL_TIMEOUT_MILLIS = 3_000L
        val PROBE_KEY = SnapshotKey.SCREEN_BRIGHTNESS
        val SERVICE_INFO = ServiceInfo(
            uid = ServiceInfo.UNKNOWN_ID,
            pid = ServiceInfo.UNKNOWN_ID,
            backend = PrivilegedApi.BACKEND_PSERVER,
            apiVersion = PrivilegedApi.VERSION,
        )
    }
}
