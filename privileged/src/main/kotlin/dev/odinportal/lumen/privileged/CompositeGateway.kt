package dev.odinportal.lumen.privileged

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

object PrivilegedGateways {
    fun select(context: Context): CompositeGateway {
        val appContext = context.applicationContext
        val shizuku = ShizukuGateway(appContext)
        val appUidReader = AppUidSettingsReader(appContext.contentResolver)
        return CompositeGateway(
            primary = PServerGateway(appContext),
            fallback = shizuku,
            fallbackAvailable = shizuku::isInstalled,
            appUidReads = { withContext(Dispatchers.IO) { appUidReader.readAll() } },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
    }
}

/**
 * PServer (Tier 1) when its probe passes, otherwise Shizuku (Tier 2) when installed, otherwise none.
 * Snapshots prefer values readable from Lumen's own uid and ask the active backend only for the rest.
 * Freezing a game, reading whether it still runs, and turning Lumen's accessibility service back on go through Shizuku only: a
 * PServer command may not carry text derived from a package name (SECURITY.md principle 7), so with PServer active Shizuku is
 * started beside it the first time one of them is needed.
 */
class CompositeGateway internal constructor(
    private val primary: PrivilegedGateway,
    private val fallback: PrivilegedGateway,
    private val fallbackAvailable: () -> Boolean,
    private val appUidReads: suspend () -> Map<SnapshotKey, AppUidRead>,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) : PrivilegedGateway {

    private val lock = Any()
    private val mutableState = MutableStateFlow<PrivilegedState>(PrivilegedState.NotRunning)
    override val state: StateFlow<PrivilegedState> = mutableState.asStateFlow()

    private var started = false
    private var primaryGeneration = 0
    private var primaryJob: Job? = null
    private var fallbackJob: Job? = null
    private var active: PrivilegedGateway? = null

    /** Shizuku runs beside an active PServer for freezing ([prepareAppFreeze]). */
    private var freezeHelper = false

    val activeBackend: PrivilegedGateway? get() = synchronized(lock) { active }

    override fun start() {
        synchronized(lock) {
            if (started) return
            started = true
            mutableState.value = PrivilegedState.Connecting
            primary.start()
            collectPrimaryLocked()
        }
    }

    /**
     * Probes PServer again and retries Shizuku when it is not connected, including a Shizuku installed
     * after [start]. A connected PServer is kept; a connected Shizuku is kept until PServer passes.
     */
    override fun reconnect() {
        synchronized(lock) {
            if (!started) {
                start()
                return
            }
            if (active === primary && primary.state.value is PrivilegedState.Connected) return
            primaryJob?.cancel()
            if (fallbackJob != null && fallback.state.value !is PrivilegedState.Connected) fallback.reconnect()
            primary.reconnect()
            collectPrimaryLocked()
        }
    }

    override fun requestPermission() {
        synchronized(lock) { active }?.requestPermission()
    }

    override suspend fun readSnapshot(): DeviceSnapshot? =
        (readSnapshotResult() as? SnapshotResult.Success)?.snapshot

    override suspend fun readSnapshotResult(): SnapshotResult {
        val values = LinkedHashMap<SnapshotKey, String?>()
        for ((key, read) in appUidReads()) {
            if (read is AppUidRead.Readable) values[key] = read.value
        }
        val backend = synchronized(lock) { active }
        val needsBackend = SnapshotKey.entries.any { it !in values }
        if (needsBackend && backend != null && backend.state.value is PrivilegedState.Connected) {
            when (val result = backend.readSnapshotResult()) {
                is SnapshotResult.Success -> result.snapshot.values.forEach { (key, value) ->
                    if (key !in values) values[key] = value
                }
                is SnapshotResult.Failed -> return result
                is SnapshotResult.Unavailable -> Unit
            }
        }
        if (values.isEmpty()) return SnapshotResult.Unavailable(state.value)
        return SnapshotResult.Success(DeviceSnapshot(values, clock()))
    }

    override fun prepareAppFreeze() {
        synchronized(lock) { freezeBackendLocked() }
    }

    override fun requestAppFreezePermission() {
        synchronized(lock) { freezeBackendLocked() }?.requestPermission()
    }

    override suspend fun odinHomeProtection(): Boolean? = rootOrNull()?.odinHomeProtection()

    override suspend fun setHomeButtonProtection(on: Boolean): Boolean? = rootOrNull()?.setHomeButtonProtection(on)

    override suspend fun setRadio(radio: QuickRadio, on: Boolean): Boolean = rootOrNull()?.setRadio(radio, on) == true

    override suspend fun deviceTuning(): DeviceTuningValues? = rootOrNull()?.deviceTuning()

    override suspend fun setPerformanceMode(mode: Int): Boolean = rootOrNull()?.setPerformanceMode(mode) == true

    override suspend fun setRefreshRate(hz: Int): Boolean = rootOrNull()?.setRefreshRate(hz) == true

    override suspend fun setDeviceSwitch(switch: DeviceSwitch, on: Boolean): Boolean = rootOrNull()?.setDeviceSwitch(switch, on) == true

    override suspend fun setLightBrightness(tenths: Int): Boolean = rootOrNull()?.setLightBrightness(tenths) == true

    override suspend fun stickLights(): DeviceTuningValues? = rootOrNull()?.stickLights()

    override suspend fun playStickLightFrames(frames: IntArray, enableFirst: Boolean, disableAfter: Boolean): Boolean =
        rootOrNull()?.playStickLightFrames(frames, enableFirst, disableAfter) == true

    override suspend fun setDeviceChoice(choice: DeviceChoice, value: Int): Boolean = rootOrNull()?.setDeviceChoice(choice, value) == true

    override suspend fun deviceVitals(): DeviceVitals? = rootOrNull()?.deviceVitals()

    override suspend fun perfSample(): PerfSample? = rootOrNull()?.perfSample()

    override suspend fun setAirplaneMode(on: Boolean): Boolean = rootOrNull()?.setAirplaneMode(on) == true

    override suspend fun airplaneMode(): Boolean? = rootOrNull()?.airplaneMode()

    override suspend fun setBatterySaver(on: Boolean): Boolean = rootOrNull()?.setBatterySaver(on) == true

    override suspend fun batterySaver(): Boolean? = rootOrNull()?.batterySaver()

    override suspend fun wifiNetworkName(): String? = rootOrNull()?.wifiNetworkName()

    override suspend fun reboot(): Boolean = rootOrNull()?.reboot() == true

    override suspend fun shutdown(): Boolean = rootOrNull()?.shutdown() == true

    override suspend fun takeScreenshot(): Boolean = rootOrNull()?.takeScreenshot() == true

    override suspend fun setFanMode(mode: Int): Boolean = rootOrNull()?.setFanMode(mode) == true

    override suspend fun setVibration(tenths: Int): Boolean = rootOrNull()?.setVibration(tenths) == true

    override suspend fun grantQuickSettings(): Boolean = rootOrNull()?.grantQuickSettings() == true

    /** PServer when it is the active, connected backend (the only one that may write a non-public setting). */
    private suspend fun rootOrNull(): PrivilegedGateway? {
        if (!synchronized(lock) { started && active === primary }) return null
        awaitConnected(primary)
        return primary.takeIf { it.state.value is PrivilegedState.Connected }
    }

    override suspend fun freezeApp(packageName: String): FreezeResult = freezeRouted { it.freezeApp(packageName) }

    override suspend fun unfreezeApp(packageName: String): FreezeResult = freezeRouted { it.unfreezeApp(packageName) }

    /** True only while PServer (root cgroup freezer, ADR-0021) is the active backend: then native children are stopped too. */
    override val freezesNativeChildren: Boolean
        get() = synchronized(lock) { started && active === primary && primary.state.value is PrivilegedState.Connected }

    /**
     * PServer's cgroup freeze stops a game's native children too, so it is preferred whenever it is the active backend; a
     * PServer that can't (not connected) says so and Shizuku's `am freeze` is used instead.
     */
    private suspend fun freezeRouted(call: suspend (PrivilegedGateway) -> FreezeResult): FreezeResult {
        val usePrimary = synchronized(lock) { started && active === primary }
        if (usePrimary) {
            awaitConnected(primary)
            if (primary.state.value is PrivilegedState.Connected) {
                val result = call(primary)
                if (result !is FreezeResult.Unavailable) return result
            }
        }
        return freezeVia(call)
    }

    /**
     * Through the same Shizuku that freezes: a PServer command may not carry a package name either. A read isn't worth
     * waiting for: only a Shizuku that is connecting gets [RUN_STATE_CONNECT_WAIT_MILLIS].
     */
    override suspend fun readRunState(packageName: String): RunStateResult {
        val backend = synchronized(lock) { freezeBackendLocked() } ?: return RunStateResult.Unavailable(state.value)
        if (backend.state.value == PrivilegedState.Connecting) {
            withTimeoutOrNull(RUN_STATE_CONNECT_WAIT_MILLIS) { backend.state.first { it != PrivilegedState.Connecting } }
        }
        return backend.readRunState(packageName)
    }

    /**
     * Like [readRunState]: the backend that freezes apps reads the task list; with no answer from it (Shizuku not running
     * or not allowed), PServer reads it as root. Without a task, Resume sends GameNative a new launch, which restarts
     * "Launching game..." over the running game (2026-12-10).
     */
    override suspend fun taskIdOf(packageName: String): Int? {
        val backend = synchronized(lock) { freezeBackendLocked() }
        if (backend != null) {
            if (backend.state.value == PrivilegedState.Connecting) {
                withTimeoutOrNull(RUN_STATE_CONNECT_WAIT_MILLIS) { backend.state.first { it != PrivilegedState.Connecting } }
            }
            backend.taskIdOf(packageName)?.let { return it }
        }
        val root = synchronized(lock) { primary.takeIf { started && backend !== primary } } ?: return null
        if (root.state.value == PrivilegedState.Connecting) {
            withTimeoutOrNull(RUN_STATE_CONNECT_WAIT_MILLIS) { root.state.first { it != PrivilegedState.Connecting } }
        }
        return root.taskIdOf(packageName)
    }

    override val reachesAppData: Boolean get() = fallbackAvailable()

    /**
     * Save sync's Android/data files go through Shizuku only: a PServer command may not carry a path (SECURITY.md
     * principle 7). Shizuku is started beside PServer the first time, like for freezing.
     */
    private suspend fun appDataBackend(): PrivilegedGateway? {
        val backend = synchronized(lock) { freezeBackendLocked() } ?: return null
        if (backend.state.value == PrivilegedState.Connecting) {
            withTimeoutOrNull(APP_DATA_CONNECT_WAIT_MILLIS) { backend.state.first { it != PrivilegedState.Connecting } }
        }
        return backend
    }

    override suspend fun listAppData(path: String): List<AppDataEntry>? = appDataBackend()?.listAppData(path)

    override suspend fun readAppData(path: String, maxBytes: Int): ByteArray? = appDataBackend()?.readAppData(path, maxBytes)

    override suspend fun writeAppData(path: String, bytes: ByteArray): Boolean = appDataBackend()?.writeAppData(path, bytes) ?: false

    override suspend fun makeAppDataFolder(path: String): Boolean = appDataBackend()?.makeAppDataFolder(path) ?: false

    /** Only PServer can read it: GameNative's files are its own, out of Shizuku's (the shell uid's) reach. */
    override suspend fun gameNativeContainer(): String? {
        val root = synchronized(lock) { primary.takeIf { started } } ?: return null
        if (root.state.value == PrivilegedState.Connecting) {
            withTimeoutOrNull(RUN_STATE_CONNECT_WAIT_MILLIS) { root.state.first { it != PrivilegedState.Connecting } }
        }
        return root.gameNativeContainer()
    }

    /**
     * Through Shizuku only: the list written holds other apps' component names, which a PServer command may not carry. It
     * runs once, when Lumen finds its service gone, often just after Lumen started: a Shizuku that is still coming up
     * (no binder yet, or connecting) gets [ACCESSIBILITY_CONNECT_WAIT_MILLIS]; one that needs permission or failed is
     * not waited for.
     */
    override suspend fun enableOwnAccessibilityService(): AccessibilityEnableResult {
        val backend = synchronized(lock) { freezeBackendLocked() } ?: return AccessibilityEnableResult.Unavailable(state.value)
        if (backend.state.value.isComingUp()) {
            withTimeoutOrNull(ACCESSIBILITY_CONNECT_WAIT_MILLIS) { backend.state.first { !it.isComingUp() } }
        }
        return backend.enableOwnAccessibilityService()
    }

    private fun PrivilegedState.isComingUp(): Boolean = this == PrivilegedState.NotRunning || this == PrivilegedState.Connecting

    /** A Shizuku that is still connecting gets [FREEZE_CONNECT_WAIT_MILLIS]; it says Unavailable itself after that. */
    private suspend fun freezeVia(call: suspend (PrivilegedGateway) -> FreezeResult): FreezeResult {
        val backend = synchronized(lock) { freezeBackendLocked() } ?: return FreezeResult.Unavailable(state.value)
        awaitConnected(backend)
        return call(backend)
    }

    private suspend fun awaitConnected(backend: PrivilegedGateway) {
        if (backend.state.value !is PrivilegedState.Connected) {
            withTimeoutOrNull(FREEZE_CONNECT_WAIT_MILLIS) { backend.state.first { it is PrivilegedState.Connected } }
        }
    }

    private fun freezeBackendLocked(): PrivilegedGateway? {
        if (!started) return null
        if (active === fallback) return fallback
        if (!fallbackAvailable()) return null
        if (fallbackJob == null && !freezeHelper) {
            freezeHelper = true
            fallback.start()
        }
        return fallback
    }

    override fun stop() {
        synchronized(lock) {
            if (!started) return
            started = false
            primaryGeneration += 1
            primaryJob?.cancel()
            primaryJob = null
            fallbackJob?.cancel()
            if (fallbackJob != null || freezeHelper) fallback.stop()
            freezeHelper = false
            fallbackJob = null
            primary.stop()
            active = null
            mutableState.value = PrivilegedState.NotRunning
        }
    }

    private fun collectPrimaryLocked() {
        primaryGeneration += 1
        val generation = primaryGeneration
        primaryJob = scope.launch { primary.state.collect { onPrimaryState(generation, it) } }
    }

    private fun onPrimaryState(generation: Int, primaryState: PrivilegedState) {
        synchronized(lock) {
            if (!started || generation != primaryGeneration) return
            when (primaryState) {
                is PrivilegedState.Connected -> {
                    stopFallbackLocked()
                    active = primary
                    mutableState.value = primaryState
                }
                PrivilegedState.NotRunning, PrivilegedState.Connecting, PrivilegedState.PermissionRequired -> {
                    if (active !== fallback) {
                        active = null
                        mutableState.value = PrivilegedState.Connecting
                    }
                }
                PrivilegedState.NotInstalled, is PrivilegedState.Failed -> useFallbackLocked()
            }
        }
    }

    private fun useFallbackLocked() {
        if (fallbackJob != null) return
        if (!fallbackAvailable()) {
            active = null
            mutableState.value = PrivilegedState.NotInstalled
            return
        }
        active = fallback
        fallback.start()
        fallbackJob = scope.launch {
            fallback.state.collect { fallbackState ->
                synchronized(lock) {
                    if (active === fallback) mutableState.value = fallbackState
                }
            }
        }
    }

    private fun stopFallbackLocked() {
        val job = fallbackJob ?: return
        job.cancel()
        fallbackJob = null
        // still wanted for freezing: kept running beside PServer
        if (freezeHelper) return
        fallback.stop()
    }

    internal companion object {
        const val FREEZE_CONNECT_WAIT_MILLIS = 2_000L
        const val RUN_STATE_CONNECT_WAIT_MILLIS = 1_000L

        /** Save sync can wait for Shizuku to bind the first time (it runs before a game starts, or after). */
        const val APP_DATA_CONNECT_WAIT_MILLIS = 5_000L
        const val ACCESSIBILITY_CONNECT_WAIT_MILLIS = 3_000L
    }
}
