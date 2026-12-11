package dev.odinportal.lumen.privileged

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuGatewayTest {
    private val bridge = FakeBridge()
    private var now = 7L
    private val gateway = ShizukuGateway(
        bridge = bridge,
        worker = Executor { it.run() },
        bounded = BoundedCaller("test-shizuku-call", 1_000),
        clock = { now },
    )

    @Test
    fun absentManagerAndNoBinderIsNotInstalled() {
        bridge.installed = false
        gateway.start()
        assertEquals(PrivilegedState.NotInstalled, gateway.state.value)
        assertTrue(bridge.events != null)
    }

    @Test
    fun installedButNotRunningThenFullConnectFlow() {
        gateway.start()
        assertEquals(PrivilegedState.NotRunning, gateway.state.value)

        bridge.binderAlive = true
        bridge.events!!.onBinderReceived()
        assertEquals(PrivilegedState.PermissionRequired, gateway.state.value)

        gateway.requestPermission()
        assertEquals(listOf(ShizukuGateway.PERMISSION_REQUEST_CODE), bridge.permissionRequests)

        bridge.permission = true
        bridge.events!!.onPermissionResult(ShizukuGateway.PERMISSION_REQUEST_CODE, granted = true)
        assertEquals(PrivilegedState.Connecting, gateway.state.value)
        assertEquals(1, bridge.binds.size)

        val client = FakeClient()
        bridge.binds.single().connect(client)
        assertTrue(client.attached)
        assertEquals(PrivilegedState.Connected(client.serviceInfo), gateway.state.value)
    }

    @Test
    fun deniedPermissionStaysPermissionRequiredAndIgnoresForeignRequestCodes() {
        bridge.binderAlive = true
        gateway.start()
        bridge.events!!.onPermissionResult(requestCode = 1, granted = true)
        assertEquals(PrivilegedState.PermissionRequired, gateway.state.value)
        bridge.events!!.onPermissionResult(ShizukuGateway.PERMISSION_REQUEST_CODE, granted = false)
        assertEquals(PrivilegedState.PermissionRequired, gateway.state.value)
        assertTrue(bridge.binds.isEmpty())
    }

    @Test
    fun requestPermissionIsIgnoredOutsidePermissionRequired() {
        gateway.start()
        gateway.requestPermission()
        assertTrue(bridge.permissionRequests.isEmpty())
    }

    @Test
    fun oldServerVersionFails() {
        bridge.binderAlive = true
        bridge.version = 11
        gateway.start()
        assertTrue(gateway.state.value is PrivilegedState.Failed)
        assertTrue(bridge.binds.isEmpty())
    }

    @Test
    fun repeatedBinderReceivedDoesNotRebind() {
        connect()
        bridge.events!!.onBinderReceived()
        assertEquals(1, bridge.binds.size)
    }

    @Test
    fun shizukuDeathDestroysTheLiveInstanceAndRebindsOnReturn() {
        val first = connect()
        bridge.binderAlive = false
        bridge.events!!.onBinderDead()
        assertEquals(PrivilegedState.NotRunning, gateway.state.value)
        assertTrue(first.destroyed)
        assertTrue(first.unlinked)

        bridge.binderAlive = true
        bridge.events!!.onBinderReceived()
        assertEquals(2, bridge.binds.size)
        val second = FakeClient()
        bridge.binds.last().connect(second)
        assertEquals(PrivilegedState.Connected(second.serviceInfo), gateway.state.value)
    }

    @Test
    fun staleConnectionFromAnEarlierBindIsDestroyedAndIgnored() {
        bridge.binderAlive = true
        bridge.permission = true
        gateway.start()
        val firstBind = bridge.binds.single()

        bridge.events!!.onBinderDead()
        bridge.events!!.onBinderReceived()
        assertEquals(2, bridge.binds.size)

        val stale = FakeClient()
        firstBind.connect(stale)
        assertTrue(stale.destroyed)
        assertFalse(stale.attached)
        assertEquals(PrivilegedState.Connecting, gateway.state.value)

        val current = FakeClient()
        bridge.binds.last().connect(current)
        assertEquals(PrivilegedState.Connected(current.serviceInfo), gateway.state.value)
    }

    @Test
    fun helperDeathWhileShizukuAliveUnbindsItAndBindsAFreshOne() {
        val client = connect()
        client.die()
        assertTrue(bridge.binds.first().unbound)
        assertEquals(2, bridge.binds.size)
        assertEquals(PrivilegedState.Connecting, gateway.state.value)

        val fresh = FakeClient()
        bridge.binds.last().connect(fresh)
        assertTrue(fresh.attached)
        assertEquals(PrivilegedState.Connected(fresh.serviceInfo), gateway.state.value)
    }

    @Test
    fun theLostHelperIsUnboundBeforeTheFreshBind() {
        val worker = QueueExecutor()
        val queued = ShizukuGateway(bridge, worker, BoundedCaller("test-shizuku-order", 1_000), clock = { 7L })
        bridge.binderAlive = true
        bridge.permission = true
        queued.start()
        worker.runAll()
        val client = FakeClient()
        bridge.binds.single().connect(client)
        worker.runAll()

        client.die()
        worker.runAll()

        // Shizuku removes a user service by tag: an unbind after the fresh bind would end the fresh helper
        assertEquals(listOf("bind", "unbind 0", "bind"), bridge.log)
    }

    @Test
    fun helpersThatKeepDyingStopAfterTheRebindBudget() {
        connect().die()
        repeat(ShizukuGateway.MAX_AUTO_REBINDS - 1) {
            FakeClient().also { bridge.binds.last().connect(it) }.die()
        }
        assertEquals(PrivilegedState.Connecting, gateway.state.value)
        FakeClient().also { bridge.binds.last().connect(it) }.die()

        assertTrue(gateway.state.value is PrivilegedState.Failed)
        assertEquals(ShizukuGateway.MAX_AUTO_REBINDS + 1, bridge.binds.size)
        assertTrue(bridge.binds.all { it.unbound })

        gateway.reconnect()
        assertEquals(PrivilegedState.Connecting, gateway.state.value)
        assertEquals(ShizukuGateway.MAX_AUTO_REBINDS + 2, bridge.binds.size)
    }

    @Test
    fun aStableConnectionRefillsTheRebindBudget() {
        connect().die()
        repeat(5) {
            val client = FakeClient()
            bridge.binds.last().connect(client)
            now += ShizukuGateway.STABLE_CONNECTION_MILLIS
            client.die()
            assertEquals(PrivilegedState.Connecting, gateway.state.value)
        }
    }

    @Test
    fun aHelperFoundDeadDuringTheHandshakeIsReplaced() {
        bridge.binderAlive = true
        bridge.permission = true
        gateway.start()
        // Shizuku handed over the helper of a Lumen process that just died; it exits as this one attaches
        val ending = FakeClient(attachFailure = IllegalStateException("the privileged service is shutting down"))
        bridge.binds.single().connect(ending)
        assertTrue(bridge.binds.first().unbound)
        assertEquals(2, bridge.binds.size)
        assertEquals(PrivilegedState.Connecting, gateway.state.value)

        val fresh = FakeClient()
        bridge.binds.last().connect(fresh)
        assertEquals(PrivilegedState.Connected(fresh.serviceInfo), gateway.state.value)
    }

    @Test
    fun aHelperDeadBeforeItCouldBeLinkedIsReplaced() {
        bridge.binderAlive = true
        bridge.permission = true
        gateway.start()
        bridge.binds.single().connect(FakeClient().apply { alive = false })
        assertEquals(2, bridge.binds.size)
        assertEquals(PrivilegedState.Connecting, gateway.state.value)
    }

    @Test
    fun shizukuDisconnectingTheHelperBindsAFreshOne() {
        connect()
        bridge.binds.single().lose("Shizuku disconnected the privileged service")
        assertEquals(2, bridge.binds.size)
        assertEquals(PrivilegedState.Connecting, gateway.state.value)
    }

    @Test
    fun unexpectedServiceUidIsRejectedAndDestroyed() {
        bridge.binderAlive = true
        bridge.permission = true
        gateway.start()
        val client = FakeClient(serviceInfo = ServiceInfo(10_500, 99, PrivilegedApi.BACKEND_SHIZUKU, PrivilegedApi.VERSION))
        bridge.binds.single().connect(client)
        val state = gateway.state.value
        assertTrue(state is PrivilegedState.Failed && "uid 10500" in state.reason)
        assertTrue(client.destroyed)
    }

    @Test
    fun apiVersionMismatchIsRejected() {
        bridge.binderAlive = true
        bridge.permission = true
        gateway.start()
        bridge.binds.single().connect(FakeClient(serviceInfo = ServiceInfo(2000, 99, PrivilegedApi.BACKEND_SHIZUKU, 99)))
        assertTrue(gateway.state.value is PrivilegedState.Failed)
    }

    @Test
    fun readSnapshotDecodesValidatedValues() = runBlocking {
        val client = connect()
        client.snapshot = SnapshotKey.entries.associate { it.name to "${it.ordinal}\n" } +
            (SnapshotKey.FAN_MODE.name to null)
        val snapshot = gateway.readSnapshot()!!
        assertEquals("0", snapshot.values[SnapshotKey.MIN_REFRESH_RATE])
        assertEquals(null, snapshot.values[SnapshotKey.FAN_MODE])
        assertEquals(7L, snapshot.capturedAtMillis)
    }

    @Test
    fun readSnapshotWithUnknownKeyFailsLoudly() = runBlocking {
        val client = connect()
        client.snapshot = SnapshotKey.entries.associate { it.name to "1" } + ("global.adb_enabled" to "1")
        val result = gateway.readSnapshotResult()
        assertTrue(result is SnapshotResult.Failed && result.failure is PrivilegedFailure.InvalidReply)
    }

    @Test
    fun freezeAndUnfreezeGoToTheServiceWhenConnected() = runBlocking {
        val client = connect()
        client.freezeReply = 2
        assertEquals(FreezeResult.Done(2), gateway.freezeApp("com.retroarch"))
        assertEquals(FreezeResult.Done(2), gateway.unfreezeApp("com.retroarch"))
        assertEquals(listOf("freeze com.retroarch", "unfreeze com.retroarch"), client.freezeCalls)
    }

    @Test
    fun freezeRepliesFromTheServiceAreDecoded() = runBlocking {
        val client = connect()
        client.freezeReply = AppFreezePolicy.REPLY_NOT_RUNNING
        assertEquals(FreezeResult.NotRunning, gateway.freezeApp("com.retroarch"))
        client.freezeReply = AppFreezePolicy.REPLY_REFUSED
        assertEquals(FreezeResult.Refused, gateway.freezeApp("com.android.systemui"))
        client.freezeReply = AppFreezePolicy.REPLY_FAILED
        assertTrue(gateway.freezeApp("com.retroarch") is FreezeResult.Failed)
    }

    @Test
    fun malformedPackageIsRefusedWithoutCallingTheService() = runBlocking {
        val client = connect()
        assertEquals(FreezeResult.Refused, gateway.freezeApp("com.retroarch; reboot"))
        assertTrue(client.freezeCalls.isEmpty())
    }

    @Test
    fun freezeWhileDisconnectedIsUnavailableAndNeverClaimsSuccess() = runBlocking {
        gateway.start()
        assertEquals(FreezeResult.Unavailable(PrivilegedState.NotRunning), gateway.freezeApp("com.retroarch"))
        assertEquals(FreezeResult.Unavailable(PrivilegedState.NotRunning), gateway.unfreezeApp("com.retroarch"))
    }

    @Test
    fun runStateGoesToTheServiceAndIsDecoded() = runBlocking {
        val client = connect()
        client.runStateReply = AppRunStatePolicy.FLAG_TASK or AppRunStatePolicy.FLAG_CHILD_PROCESS
        assertEquals(
            RunStateResult.Seen(PackageRunState(hasTask = true, hasAppProcess = false, hasChildProcess = true)),
            gateway.readRunState("app.gamenative"),
        )
        client.runStateReply = AppRunStatePolicy.REPLY_REFUSED
        assertEquals(RunStateResult.Refused, gateway.readRunState("com.android.systemui"))
        client.runStateReply = AppRunStatePolicy.REPLY_FAILED
        assertTrue(gateway.readRunState("com.retroarch") is RunStateResult.Failed)
        assertEquals(listOf("runState app.gamenative", "runState com.android.systemui", "runState com.retroarch"), client.freezeCalls)
    }

    @Test
    fun taskIdGoesToTheServiceAndOnlyAnIdComesBack() = runBlocking {
        val client = connect()
        client.taskIdReply = 412
        assertEquals(412, gateway.taskIdOf("app.gamenative"))
        client.taskIdReply = AppRunStatePolicy.REPLY_NO_TASK
        assertNull(gateway.taskIdOf("app.gamenative"))
        client.taskIdReply = AppRunStatePolicy.REPLY_REFUSED
        assertNull(gateway.taskIdOf("com.android.systemui"))
        assertNull(gateway.taskIdOf("com.retroarch; ps -A"))
        assertEquals(listOf("taskIdOf app.gamenative", "taskIdOf app.gamenative", "taskIdOf com.android.systemui"), client.freezeCalls)
    }

    @Test
    fun appDataOutsideAnEmulatorsFilesFolderIsNeverSent() = runBlocking {
        val client = connect()
        val psp = "/storage/emulated/0/Android/data/org.ppsspp.ppsspp/files"
        assertEquals(listOf(AppDataEntry("PSP", true, 5)), gateway.listAppData(psp))
        assertNull(gateway.listAppData("/storage/emulated/0/Android/data/com.whatsapp/files"))
        assertNull(gateway.listAppData("$psp/../../com.whatsapp/files"))
        assertFalse(gateway.makeAppDataFolder("/data/data/org.ppsspp.ppsspp"))
        assertTrue(gateway.makeAppDataFolder("$psp/PSP"))
        assertEquals(listOf("list $psp", "mkdir $psp/PSP"), client.appDataCalls)
    }

    @Test
    fun runStateOfAMalformedPackageIsRefusedWithoutCallingTheService() = runBlocking {
        val client = connect()
        assertEquals(RunStateResult.Refused, gateway.readRunState("com.retroarch; ps -A"))
        assertTrue(client.freezeCalls.isEmpty())
    }

    @Test
    fun runStateWhileDisconnectedIsUnavailable() = runBlocking {
        gateway.start()
        assertEquals(RunStateResult.Unavailable(PrivilegedState.NotRunning), gateway.readRunState("com.retroarch"))
    }

    @Test
    fun turningTheServiceBackOnGoesToTheServiceAndIsDecoded() = runBlocking {
        val client = connect()
        client.accessibilityReply = OwnAccessibilityPolicy.REPLY_ENABLED
        assertEquals(AccessibilityEnableResult.Enabled, gateway.enableOwnAccessibilityService())
        client.accessibilityReply = OwnAccessibilityPolicy.REPLY_ALREADY_ON
        assertEquals(AccessibilityEnableResult.AlreadyOn, gateway.enableOwnAccessibilityService())
        client.accessibilityReply = OwnAccessibilityPolicy.REPLY_REFUSED
        assertEquals(AccessibilityEnableResult.Refused, gateway.enableOwnAccessibilityService())
        client.accessibilityReply = OwnAccessibilityPolicy.REPLY_FAILED
        assertTrue(gateway.enableOwnAccessibilityService() is AccessibilityEnableResult.Failed)
        client.accessibilityReply = 7
        assertTrue(gateway.enableOwnAccessibilityService() is AccessibilityEnableResult.Failed)
        assertEquals(List(5) { "enableOwnAccessibilityService" }, client.freezeCalls)
    }

    @Test
    fun turningTheServiceBackOnWhileDisconnectedIsUnavailable() = runBlocking {
        gateway.start()
        assertEquals(AccessibilityEnableResult.Unavailable(PrivilegedState.NotRunning), gateway.enableOwnAccessibilityService())
    }

    @Test
    fun readSnapshotWhileDisconnectedIsUnavailable() = runBlocking {
        gateway.start()
        assertEquals(SnapshotResult.Unavailable(PrivilegedState.NotRunning), gateway.readSnapshotResult())
        assertEquals(null, gateway.readSnapshot())
    }

    @Test
    fun stopDestroysUnbindsAndUnregisters() {
        val client = connect()
        gateway.stop()
        assertEquals(PrivilegedState.NotRunning, gateway.state.value)
        assertTrue(client.destroyed)
        assertTrue(bridge.binds.single().unbound)
        assertEquals(null, bridge.events)
    }

    @Test
    fun listenerEventsAreHandledOnTheWorkerNotTheCallingThread() {
        val worker = QueueExecutor()
        val queued = ShizukuGateway(bridge, worker, BoundedCaller("test-shizuku-queued", 1_000), clock = { 7L })
        bridge.binderAlive = true
        bridge.permission = true

        queued.start()
        assertEquals(PrivilegedState.NotRunning, queued.state.value)
        assertTrue(bridge.binds.isEmpty())
        worker.runAll()
        assertEquals(PrivilegedState.Connecting, queued.state.value)
        assertEquals(1, bridge.binds.size)

        bridge.events!!.onBinderDead()
        assertEquals(PrivilegedState.Connecting, queued.state.value)
        worker.runAll()
        assertEquals(PrivilegedState.NotRunning, queued.state.value)
        assertTrue(bridge.binds.single().unbound)
    }

    @Test
    fun hungBindFailsWithATypedTimeout() {
        val release = CountDownLatch(1)
        bridge.bindBlocker = release
        bridge.binderAlive = true
        bridge.permission = true
        val slow = ShizukuGateway(bridge, Executor { it.run() }, BoundedCaller("test-shizuku-slow", 100), clock = { 7L })

        slow.start()
        release.countDown()

        val state = slow.state.value
        assertTrue(state is PrivilegedState.Failed && "exceeded 100 ms" in state.reason)
    }

    @Test
    fun reconnectRetriesAfterAFailure() {
        bridge.binderAlive = true
        bridge.version = 11
        gateway.start()
        assertTrue(gateway.state.value is PrivilegedState.Failed)

        bridge.version = 13
        bridge.permission = true
        gateway.reconnect()

        assertEquals(PrivilegedState.Connecting, gateway.state.value)
        assertEquals(1, bridge.binds.size)
    }

    @Test
    fun reconnectKeepsAConnectedServiceAndRebindsADeadOne() {
        val client = connect()
        gateway.reconnect()
        assertEquals(1, bridge.binds.size)
        assertEquals(PrivilegedState.Connected(client.serviceInfo), gateway.state.value)

        // a dead helper is replaced without waiting for reconnect
        client.die()

        assertEquals(2, bridge.binds.size)
        assertEquals(PrivilegedState.Connecting, gateway.state.value)
    }

    @Test
    fun reconnectStartsAStoppedGateway() {
        gateway.reconnect()
        assertTrue(bridge.events != null)
        assertEquals(PrivilegedState.NotRunning, gateway.state.value)
    }

    private fun connect(): FakeClient {
        bridge.binderAlive = true
        bridge.permission = true
        gateway.start()
        val client = FakeClient()
        bridge.binds.last().connect(client)
        assertEquals(PrivilegedState.Connected(client.serviceInfo), gateway.state.value)
        return client
    }

    private class FakeBinding(
        val onConnected: (PrivilegedServiceClient) -> Unit,
        val onLost: (String) -> Unit,
        private val log: MutableList<String>,
        private val index: Int,
    ) : ServiceBinding {
        var unbound = false

        fun connect(client: PrivilegedServiceClient) = onConnected(client)

        fun lose(reason: String) = onLost(reason)

        override fun unbind() {
            unbound = true
            log += "unbind $index"
        }
    }

    private class QueueExecutor : Executor {
        private val tasks = ArrayDeque<Runnable>()

        override fun execute(command: Runnable) {
            tasks.addLast(command)
        }

        fun runAll() {
            while (tasks.isNotEmpty()) tasks.removeFirst().run()
        }
    }

    private class FakeBridge : ShizukuBridge {
        var bindBlocker: CountDownLatch? = null
        var installed = true
        var binderAlive = false
        var version = 13
        var permission = false
        var events: ShizukuEvents? = null
        val permissionRequests = mutableListOf<Int>()
        val binds = mutableListOf<FakeBinding>()
        val log = mutableListOf<String>()

        override fun isManagerInstalled() = installed
        override fun isBinderAlive() = binderAlive
        override fun serverVersion() = version
        override fun hasPermission() = permission
        override fun requestPermission(requestCode: Int) {
            permissionRequests += requestCode
        }

        override fun registerListeners(events: ShizukuEvents) {
            this.events = events
        }

        override fun unregisterListeners() {
            events = null
        }

        override fun bindService(
            onConnected: (PrivilegedServiceClient) -> Unit,
            onLost: (String) -> Unit,
        ): ServiceBinding {
            bindBlocker?.await()
            log += "bind"
            return FakeBinding(onConnected, onLost, log, binds.size).also { binds += it }
        }
    }

    private class FakeClient(
        val serviceInfo: ServiceInfo = ServiceInfo(2000, 4242, PrivilegedApi.BACKEND_SHIZUKU, PrivilegedApi.VERSION),
        private val attachFailure: Exception? = null,
    ) : PrivilegedServiceClient {
        var alive = true
        var attached = false
        var destroyed = false
        var unlinked = false
        var snapshot: Map<String, String?> = emptyMap()
        var freezeReply = 1
        val freezeCalls = mutableListOf<String>()
        private var deathCallback: (() -> Unit)? = null

        override val isAlive: Boolean get() = alive
        override fun attach() {
            attachFailure?.let {
                alive = false
                throw it
            }
            attached = true
        }

        override fun info() = serviceInfo
        override fun readSnapshot() = snapshot
        override fun freezeApp(packageName: String): Int {
            freezeCalls += "freeze $packageName"
            return freezeReply
        }

        override fun unfreezeApp(packageName: String): Int {
            freezeCalls += "unfreeze $packageName"
            return freezeReply
        }

        var runStateReply = 0

        override fun runState(packageName: String): Int {
            freezeCalls += "runState $packageName"
            return runStateReply
        }

        var taskIdReply = AppRunStatePolicy.REPLY_NO_TASK

        override fun taskIdOf(packageName: String): Int {
            freezeCalls += "taskIdOf $packageName"
            return taskIdReply
        }

        val appDataCalls = mutableListOf<String>()

        override fun listAppData(path: String): List<String>? {
            appDataCalls += "list $path"
            return listOf(AppDataPolicy.encode(AppDataEntry("PSP", true, 5)))
        }

        override fun openAppData(path: String, write: Boolean): android.os.ParcelFileDescriptor? {
            appDataCalls += "open $path $write"
            return null
        }

        override fun makeAppDataFolder(path: String): Boolean {
            appDataCalls += "mkdir $path"
            return true
        }

        var accessibilityReply = OwnAccessibilityPolicy.REPLY_ENABLED

        override fun enableOwnAccessibilityService(): Int {
            freezeCalls += "enableOwnAccessibilityService"
            return accessibilityReply
        }

        override fun destroy() {
            destroyed = true
            alive = false
        }

        override fun linkToDeath(onDeath: () -> Unit): Boolean {
            deathCallback = onDeath
            return alive
        }

        override fun unlinkToDeath() {
            unlinked = true
            deathCallback = null
        }

        fun die() {
            alive = false
            deathCallback?.invoke()
        }
    }
}
