package dev.odinportal.lumen.privileged

import android.content.Context
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Tier 2 backend. Event-driven: Shizuku binder/permission listeners and the UserService connection
 * drive every transition; nothing polls. Listener and connection callbacks arrive on the main thread
 * and are handed to [worker]; binder calls into Shizuku go through [bounded]. Each bind gets a
 * generation number so callbacks from an earlier instance are recognised as stale and that instance
 * is destroyed. A helper that dies (or is found dead during the handshake) is replaced by a fresh bind at once, at most
 * [MAX_AUTO_REBINDS] times in a row without a connection that lasted [STABLE_CONNECTION_MILLIS].
 */
class ShizukuGateway internal constructor(
    private val bridge: ShizukuBridge,
    private val worker: Executor,
    private val bounded: BoundedCaller,
    private val clock: () -> Long = System::currentTimeMillis,
    private val freezeCalls: BoundedCaller = BoundedCaller("lumen-shizuku-freeze", FREEZE_TIMEOUT_MILLIS),
    private val runStateCalls: BoundedCaller = BoundedCaller("lumen-shizuku-run-state", RUN_STATE_TIMEOUT_MILLIS),
    private val accessibilityCalls: BoundedCaller = BoundedCaller("lumen-shizuku-accessibility", ACCESSIBILITY_TIMEOUT_MILLIS),
    private val appDataCalls: BoundedCaller = BoundedCaller("lumen-shizuku-app-data", APP_DATA_TIMEOUT_MILLIS),
) : PrivilegedGateway {

    constructor(context: Context) : this(
        bridge = RikkaShizukuBridge(context.applicationContext),
        worker = Executors.newSingleThreadExecutor(daemonThreads("lumen-shizuku")),
        bounded = BoundedCaller("lumen-shizuku-call", CALL_TIMEOUT_MILLIS),
    )

    private val lock = Any()
    private val mutableState = MutableStateFlow<PrivilegedState>(PrivilegedState.NotRunning)
    override val state: StateFlow<PrivilegedState> = mutableState.asStateFlow()

    private var started = false
    private var generation = 0
    private var binding: ServiceBinding? = null
    private var client: PrivilegedServiceClient? = null
    private var autoRebinds = 0
    private var connectedAt = 0L

    private val events = object : ShizukuEvents {
        override fun onBinderReceived() = worker.execute { evaluate() }

        override fun onBinderDead() = worker.execute { handleBinderDead() }

        override fun onPermissionResult(requestCode: Int, granted: Boolean) =
            worker.execute { handlePermissionResult(requestCode, granted) }
    }

    fun isInstalled(): Boolean = bridge.isManagerInstalled()

    override fun start() {
        synchronized(lock) {
            if (started) return
            started = true
            autoRebinds = 0
            bridge.registerListeners(events)
        }
        worker.execute { evaluate() }
    }

    /** Retries from any state but Connected: drops a stale or failed instance and evaluates again. */
    override fun reconnect() {
        val wasStarted = synchronized(lock) { started }
        if (!wasStarted) {
            start()
            return
        }
        worker.execute { retry() }
    }

    override fun requestPermission() {
        worker.execute {
            val permitted = synchronized(lock) { started && mutableState.value == PrivilegedState.PermissionRequired }
            if (permitted) {
                try {
                    bounded.call { bridge.requestPermission(PERMISSION_REQUEST_CODE) }
                } catch (failure: PrivilegedFailure) {
                    synchronized(lock) {
                        if (started) {
                            mutableState.value = PrivilegedState.Failed("Shizuku permission request failed: ${failure.message}")
                        }
                    }
                }
            }
        }
    }

    override suspend fun readSnapshot(): DeviceSnapshot? =
        (readSnapshotResult() as? SnapshotResult.Success)?.snapshot

    override suspend fun readSnapshotResult(): SnapshotResult {
        val (current, readGeneration, currentState) = synchronized(lock) { Triple(client, generation, mutableState.value) }
        if (current == null || currentState !is PrivilegedState.Connected) {
            return SnapshotResult.Unavailable(currentState)
        }
        return withContext(Dispatchers.IO) {
            try {
                val raw = bounded.call { current.readSnapshot() }
                SnapshotResult.Success(SnapshotValues.decodeSnapshot(raw, clock()))
            } catch (failure: PrivilegedFailure) {
                if (failure is PrivilegedFailure.TimedOut || failure is PrivilegedFailure.StillHung) {
                    synchronized(lock) {
                        if (readGeneration == generation) failLocked("privileged service hung: ${failure.message}")
                    }
                }
                SnapshotResult.Failed(failure)
            }
        }
    }

    override suspend fun freezeApp(packageName: String): FreezeResult = freezeCall(packageName, freeze = true)

    override suspend fun unfreezeApp(packageName: String): FreezeResult = freezeCall(packageName, freeze = false)

    /**
     * The service validates the package and finds its pids itself; this only refuses a malformed name early. A hung call
     * is reported as a failure and doesn't fail the connection: `am` can be slow while the system is busy.
     */
    private suspend fun freezeCall(packageName: String, freeze: Boolean): FreezeResult {
        if (!AppFreezePolicy.isValidPackageName(packageName)) return FreezeResult.Refused
        val (current, currentState) = synchronized(lock) { client to mutableState.value }
        if (current == null || currentState !is PrivilegedState.Connected) return FreezeResult.Unavailable(currentState)
        return withContext(Dispatchers.IO) {
            try {
                val reply = freezeCalls.call { if (freeze) current.freezeApp(packageName) else current.unfreezeApp(packageName) }
                AppFreezePolicy.decodeReply(reply)
            } catch (failure: PrivilegedFailure) {
                FreezeResult.Failed(failure.message ?: failure::class.java.simpleName)
            }
        }
    }

    /**
     * The service validates the package and reads the tasks and /proc itself; this only refuses a malformed name early. A
     * slow read is reported as a failure and doesn't fail the connection (the caller then knows nothing either way).
     */
    override suspend fun readRunState(packageName: String): RunStateResult {
        if (!AppFreezePolicy.isValidPackageName(packageName)) return RunStateResult.Refused
        val (current, currentState) = synchronized(lock) { client to mutableState.value }
        if (current == null || currentState !is PrivilegedState.Connected) return RunStateResult.Unavailable(currentState)
        return withContext(Dispatchers.IO) {
            try {
                AppRunStatePolicy.decodeReply(runStateCalls.call { current.runState(packageName) })
            } catch (failure: PrivilegedFailure) {
                RunStateResult.Failed(failure.message ?: failure::class.java.simpleName)
            }
        }
    }

    /** The id of [packageName]'s newest task; null when it has none or it can't be read (the caller then uses the intent). */
    override suspend fun taskIdOf(packageName: String): Int? {
        if (!AppFreezePolicy.isValidPackageName(packageName)) return null
        val current = synchronized(lock) { client.takeIf { mutableState.value is PrivilegedState.Connected } } ?: return null
        return withContext(Dispatchers.IO) {
            try {
                AppRunStatePolicy.decodeTaskId(runStateCalls.call { current.taskIdOf(packageName) })
            } catch (failure: PrivilegedFailure) {
                null
            }
        }
    }

    override val reachesAppData: Boolean get() = isInstalled()

    private fun connectedClient(): PrivilegedServiceClient? =
        synchronized(lock) { client.takeIf { mutableState.value is PrivilegedState.Connected } }

    /** The service checks [path] too ([AppDataPolicy]); a refused one isn't sent at all. */
    private suspend fun <T> appData(path: String, block: (PrivilegedServiceClient) -> T?): T? {
        if (!AppDataPolicy.allowed(path)) return null
        val current = connectedClient() ?: return null
        return withContext(Dispatchers.IO) {
            try {
                appDataCalls.call { block(current) }
            } catch (failure: PrivilegedFailure) {
                null
            }
        }
    }

    override suspend fun listAppData(path: String): List<AppDataEntry>? =
        appData(path) { it.listAppData(path) }?.mapNotNull(AppDataPolicy::decode)

    override suspend fun readAppData(path: String, maxBytes: Int): ByteArray? {
        val fd = appData(path) { it.openAppData(path, write = false) } ?: return null
        return withContext(Dispatchers.IO) {
            try {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
                    input.readNBytes(maxBytes + 1).takeIf { it.size <= maxBytes }
                }
            } catch (failure: java.io.IOException) {
                null
            }
        }
    }

    override suspend fun writeAppData(path: String, bytes: ByteArray): Boolean {
        val fd = appData(path) { it.openAppData(path, write = true) } ?: return false
        return withContext(Dispatchers.IO) {
            try {
                android.os.ParcelFileDescriptor.AutoCloseOutputStream(fd).use { it.write(bytes) }
                true
            } catch (failure: java.io.IOException) {
                false
            }
        }
    }

    override suspend fun makeAppDataFolder(path: String): Boolean = appData(path) { it.makeAppDataFolder(path) } ?: false

    /**
     * The service builds the component from Lumen's own package and keeps every other entry; this only needs a connection.
     * A slow write is reported as a failure and doesn't fail the connection.
     */
    override suspend fun enableOwnAccessibilityService(): AccessibilityEnableResult {
        val (current, currentState) = synchronized(lock) { client to mutableState.value }
        if (current == null || currentState !is PrivilegedState.Connected) return AccessibilityEnableResult.Unavailable(currentState)
        return withContext(Dispatchers.IO) {
            try {
                OwnAccessibilityPolicy.decodeReply(accessibilityCalls.call { current.enableOwnAccessibilityService() })
            } catch (failure: PrivilegedFailure) {
                AccessibilityEnableResult.Failed(failure.message ?: failure::class.java.simpleName)
            }
        }
    }

    override fun stop() {
        synchronized(lock) {
            if (!started) return
            started = false
            generation += 1
            releaseInstanceLocked()
            bridge.unregisterListeners()
            mutableState.value = PrivilegedState.NotRunning
        }
    }

    private fun retry() {
        synchronized(lock) {
            if (!started || mutableState.value is PrivilegedState.Connected) return
            generation += 1
            autoRebinds = 0
            releaseInstanceLocked()
        }
        rebindAfterRelease()
    }

    private fun handleBinderDead() {
        synchronized(lock) {
            if (!started) return
            generation += 1
            releaseInstanceLocked()
            mutableState.value = notRunningState()
        }
    }

    private fun handlePermissionResult(requestCode: Int, granted: Boolean) {
        if (requestCode != PERMISSION_REQUEST_CODE) return
        if (granted) {
            evaluate()
            return
        }
        synchronized(lock) {
            if (started) mutableState.value = PrivilegedState.PermissionRequired
        }
    }

    /** Runs on [worker] only, so evaluations and binds never interleave. */
    private fun evaluate() {
        val observedGeneration = synchronized(lock) {
            if (!started) return
            generation
        }
        val blocked = blockingState()
        val bindGeneration = synchronized(lock) {
            if (!started || observedGeneration != generation) return
            if (blocked != null) {
                mutableState.value = blocked
                return
            }
            if (binding != null) return
            releaseInstanceLocked()
            generation += 1
            mutableState.value = PrivilegedState.Connecting
            generation
        }
        bind(bindGeneration)
    }

    private fun blockingState(): PrivilegedState? = try {
        if (!bridge.isBinderAlive()) {
            notRunningState()
        } else {
            val version = bridge.serverVersion()
            when {
                version < MIN_SERVER_VERSION -> PrivilegedState.Failed(
                    "Shizuku server version $version is older than the required $MIN_SERVER_VERSION",
                )
                !bridge.hasPermission() -> PrivilegedState.PermissionRequired
                else -> null
            }
        }
    } catch (failure: RuntimeException) {
        PrivilegedState.Failed("reading the Shizuku state failed: ${failure.message}")
    }

    private fun bind(bindGeneration: Int) {
        val newBinding = try {
            bounded.call {
                bridge.bindService(
                    onConnected = { connected -> worker.execute { onServiceConnected(bindGeneration, connected) } },
                    onLost = { reason -> worker.execute { onServiceLost(bindGeneration, reason) } },
                )
            }
        } catch (failure: PrivilegedFailure) {
            synchronized(lock) {
                if (started && bindGeneration == generation) {
                    generation += 1
                    mutableState.value = PrivilegedState.Failed("binding the privileged service failed: ${failure.message}")
                }
            }
            return
        }
        val isCurrent = synchronized(lock) {
            val current = started && bindGeneration == generation
            if (current) binding = newBinding
            current
        }
        if (!isCurrent) unbindAsync(newBinding)
    }

    private fun onServiceConnected(connectedGeneration: Int, connected: PrivilegedServiceClient) {
        var linked = false
        var rebind = false
        synchronized(lock) {
            if (!started || connectedGeneration != generation) {
                destroyAsync(connected)
                return
            }
            linked = connected.linkToDeath {
                worker.execute { onServiceLost(connectedGeneration, "privileged service process died") }
            }
            if (linked) {
                client = connected
            } else {
                rebind = lostLocked("privileged service died before it could be linked", wasConnected = false)
            }
        }
        if (linked) completeConnection(connectedGeneration, connected) else if (rebind) rebindAfterRelease()
    }

    private fun completeConnection(connectedGeneration: Int, connected: PrivilegedServiceClient) {
        val info = try {
            bounded.call {
                connected.attach()
                connected.info()
            }
        } catch (failure: PrivilegedFailure) {
            val rebind = synchronized(lock) {
                if (connectedGeneration != generation) return
                val reason = "privileged service handshake failed: ${failure.message}"
                // a helper that died or is ending (Shizuku handed over the one its previous Lumen left, or the no-client
                // timeout ran) answers with a remote failure and is replaced; a hung one fails the connection
                if (failure is PrivilegedFailure.Remote || !connected.isAlive) {
                    lostLocked(reason, wasConnected = false)
                } else {
                    failLocked(reason)
                    false
                }
            }
            if (rebind) rebindAfterRelease()
            return
        }
        synchronized(lock) {
            if (connectedGeneration != generation) return
            val problem = validate(info)
            if (problem == null) {
                connectedAt = clock()
                mutableState.value = PrivilegedState.Connected(info)
            } else {
                failLocked(problem)
            }
        }
    }

    private fun onServiceLost(lostGeneration: Int, reason: String) {
        val rebind = synchronized(lock) {
            if (!started || lostGeneration != generation || binding == null) return
            lostLocked(reason, wasConnected = mutableState.value is PrivilegedState.Connected)
        }
        if (rebind) rebindAfterRelease()
    }

    /**
     * The current helper is gone. Returns true when the caller should [rebindAfterRelease]: Shizuku is still
     * there and the rebind budget isn't spent. A connection that lasted [STABLE_CONNECTION_MILLIS] refills the budget.
     */
    private fun lostLocked(reason: String, wasConnected: Boolean): Boolean {
        generation += 1
        releaseInstanceLocked()
        if (!bridge.isBinderAlive()) {
            mutableState.value = notRunningState()
            return false
        }
        if (wasConnected && clock() - connectedAt >= STABLE_CONNECTION_MILLIS) autoRebinds = 0
        if (autoRebinds >= MAX_AUTO_REBINDS) {
            mutableState.value = PrivilegedState.Failed(reason)
            return false
        }
        autoRebinds += 1
        mutableState.value = PrivilegedState.Connecting
        return true
    }

    /**
     * Queued behind the unbind [releaseInstanceLocked] queued: Shizuku removes a user service by its tag, so an unbind
     * (remove) of the lost instance that ran after the new bind would end the new helper.
     */
    private fun rebindAfterRelease() = worker.execute { evaluate() }

    private fun failLocked(reason: String) {
        generation += 1
        releaseInstanceLocked()
        mutableState.value = PrivilegedState.Failed(reason)
    }

    private fun releaseInstanceLocked() {
        val previousClient = client
        val previousBinding = binding
        client = null
        binding = null
        if (previousClient != null) {
            previousClient.unlinkToDeath()
            destroyAsync(previousClient)
        }
        if (previousBinding != null) unbindAsync(previousBinding)
    }

    private fun unbindAsync(previous: ServiceBinding) {
        worker.execute {
            try {
                bounded.call { previous.unbind() }
            } catch (failure: PrivilegedFailure) {
                synchronized(lock) {
                    if (started && client == null) {
                        mutableState.value = PrivilegedState.Failed("unbinding the privileged service failed: ${failure.message}")
                    }
                }
            }
        }
    }

    private fun destroyAsync(instance: PrivilegedServiceClient) {
        worker.execute {
            if (instance.isAlive) {
                try {
                    bounded.call { instance.destroy() }
                } catch (failure: PrivilegedFailure) {
                    synchronized(lock) {
                        if (started && client == null) {
                            mutableState.value = PrivilegedState.Failed(
                                "destroying a previous privileged service failed: ${failure.message}",
                            )
                        }
                    }
                }
            }
        }
    }

    private fun notRunningState(): PrivilegedState =
        if (bridge.isManagerInstalled()) PrivilegedState.NotRunning else PrivilegedState.NotInstalled

    private fun validate(info: ServiceInfo): String? = when {
        info.backend != PrivilegedApi.BACKEND_SHIZUKU -> "privileged service reported backend '${info.backend}'"
        info.apiVersion != PrivilegedApi.VERSION ->
            "privileged service API ${info.apiVersion} does not match ${PrivilegedApi.VERSION}"
        info.uid != CallerPolicy.SHELL_UID && info.uid != CallerPolicy.ROOT_UID ->
            "privileged service runs as unexpected uid ${info.uid}"
        else -> null
    }

    internal companion object {
        const val PERMISSION_REQUEST_CODE = 0x4c50
        const val MIN_SERVER_VERSION = 13
        const val CALL_TIMEOUT_MILLIS = 3_000L

        /** Fresh binds after a helper died, in a row, before the gateway reports Failed and waits for [reconnect]. */
        const val MAX_AUTO_REBINDS = 2

        /** A connection this long refills the rebind budget. */
        const val STABLE_CONNECTION_MILLIS = 60_000L

        /** Enough for `am` on every process the service may act on ([AppFreezePolicy.MAX_PROCESSES] is the hard cap). */
        const val FREEZE_TIMEOUT_MILLIS = 8_000L

        /** One task list and one pass over /proc: tens of milliseconds; a slower read tells nothing. */
        const val RUN_STATE_TIMEOUT_MILLIS = 1_500L

        /** Two reads and at most two writes of secure settings (as root, three `settings` runs). */
        const val ACCESSIBILITY_TIMEOUT_MILLIS = 3_000L

        /** One folder listed or one file opened in an emulator's Android/data folder. */
        const val APP_DATA_TIMEOUT_MILLIS = 3_000L
    }
}
