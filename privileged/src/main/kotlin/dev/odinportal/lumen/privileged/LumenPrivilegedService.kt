package dev.odinportal.lumen.privileged

import android.Manifest
import android.app.ActivityManager
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.provider.Settings
import android.system.Os
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Shizuku UserService (runs as uid 2000, or 0 when Shizuku runs as root). Shizuku instantiates it by
 * class name with the Context constructor; the Context belongs to Lumen's package, so its uid is the
 * only caller uid accepted.
 */
class LumenPrivilegedService(context: Context) : ILumenPrivileged.Stub() {
    private val ownPackage: String = context.packageName
    private val packageManager: PackageManager = context.packageManager
    private val activityManager: ActivityManager? by lazy { context.getSystemService(ActivityManager::class.java) }
    private val callerPolicy = CallerPolicy(context.applicationInfo.uid)
    private val shellResolver: ContentResolver? =
        if (Process.myUid() == CallerPolicy.SHELL_UID) {
            context.createPackageContext(SHELL_PACKAGE, 0).contentResolver
        } else {
            null
        }

    /** Packages this helper froze and hasn't unfrozen: unfrozen before it exits with no live client. */
    private val frozenHere = LinkedHashSet<String>()
    private val lifecycle = ClientLifecycle(
        schedule = ::scheduleOnce,
        release = ::unfreezeAllFrozenHere,
        exit = { exitProcess(0) },
    ).also { it.start() }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        val callingUid = Binder.getCallingUid()
        if (!callerPolicy.isAllowed(callingUid, code)) {
            throw SecurityException("uid $callingUid may not call Lumen's privileged service")
        }
        return super.onTransact(code, data, reply, flags)
    }

    override fun info(): ServiceInfo =
        ServiceInfo(Process.myUid(), Process.myPid(), PrivilegedApi.BACKEND_SHIZUKU, PrivilegedApi.VERSION)

    override fun readSnapshot(): Bundle {
        val bundle = Bundle()
        for (key in SnapshotKey.entries) {
            bundle.putString(key.name, read(key))
        }
        return bundle
    }

    /** Lumen calls this right after binding; the helper ends with the token's process ([ClientLifecycle]). */
    override fun attach(clientToken: IBinder?) {
        requireNotNull(clientToken) { "attach requires a client token" }
        lifecycle.attach(BinderToken(clientToken))
    }

    /** From Shizuku (its destroy transaction, uid 2000 or 0) or from Lumen discarding this instance. */
    override fun destroy() {
        lifecycle.destroy()
    }

    override fun freezeApp(packageName: String?): Int {
        if (packageName == null || !AppFreezePolicy.mayFreeze(packageName, ownPackage)) return AppFreezePolicy.REPLY_REFUSED
        val info = applicationInfo(packageName) ?: return AppFreezePolicy.REPLY_REFUSED
        val isSystem = info.flags and ApplicationInfo.FLAG_SYSTEM != 0
        val isPersistent = info.flags and ApplicationInfo.FLAG_PERSISTENT != 0
        if (!AppFreezePolicy.isFreezableApp(isSystem, isPersistent, info.uid)) return AppFreezePolicy.REPLY_REFUSED
        val pids = AppFreezePolicy.pidsOf(processes(), packageName, info.uid)
        if (pids.isEmpty()) return AppFreezePolicy.REPLY_NOT_RUNNING
        // written down first: a half-done freeze whose rollback failed is still unfrozen on the way out
        synchronized(frozenHere) { frozenHere += packageName }
        val frozen = mutableListOf<Int>()
        for (pid in pids) {
            if (!runFreeze(pid, freeze = true)) {
                // never leave the game half frozen
                frozen.forEach { runFreeze(it, freeze = false) }
                return AppFreezePolicy.REPLY_FAILED
            }
            frozen += pid
        }
        return frozen.size
    }

    override fun unfreezeApp(packageName: String?): Int {
        if (packageName == null || !AppFreezePolicy.mayUnfreeze(packageName, ownPackage)) return AppFreezePolicy.REPLY_REFUSED
        val info = applicationInfo(packageName) ?: return AppFreezePolicy.REPLY_NOT_RUNNING
        val pids = AppFreezePolicy.pidsOf(processes(), packageName, info.uid)
        if (pids.isEmpty()) {
            forgetFrozen(packageName)
            return AppFreezePolicy.REPLY_NOT_RUNNING
        }
        // every process is unfrozen even when one fails
        val failed = pids.count { !runFreeze(it, freeze = false) }
        if (failed != 0) return AppFreezePolicy.REPLY_FAILED
        forgetFrozen(packageName)
        return pids.size
    }

    private fun forgetFrozen(packageName: String) {
        synchronized(frozenHere) { frozenHere -= packageName }
    }

    /**
     * Runs before the helper exits with no live client: every package it froze is unfrozen, bounded by
     * [RELEASE_DEADLINE_MILLIS] (a package left over stays in Lumen's record and its next start unfreezes it).
     */
    private fun unfreezeAllFrozenHere() {
        val deadline = System.currentTimeMillis() + RELEASE_DEADLINE_MILLIS
        val packages = synchronized(frozenHere) { frozenHere.toList() }
        for (pkg in packages) {
            if (System.currentTimeMillis() > deadline) return
            try {
                unfreezeApp(pkg)
            } catch (failure: Exception) {
                continue
            }
        }
    }

    /** The one-shot no-client timeout ([ClientLifecycle.ATTACH_TIMEOUT_MILLIS]) on a daemon thread that ends with it. */
    private fun scheduleOnce(delayMillis: Long, action: () -> Unit): ClientLifecycle.Cancel {
        val executor = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "lumen-priv-attach-timeout").apply { isDaemon = true }
        }
        executor.schedule({ try { action() } finally { executor.shutdown() } }, delayMillis, TimeUnit.MILLISECONDS)
        return ClientLifecycle.Cancel { executor.shutdownNow() }
    }

    /**
     * Holds the client's binder proxy and the death recipient strongly: a proxy nothing references is collected, and its
     * death link goes with it (why earlier helpers outlived their Lumen).
     */
    private class BinderToken(private val binder: IBinder) : ClientLifecycle.Token {
        private var recipient: IBinder.DeathRecipient? = null

        override val isAlive: Boolean get() = binder.pingBinder()

        override fun linkToDeath(onDeath: () -> Unit): Boolean {
            val linked = IBinder.DeathRecipient { onDeath() }
            return try {
                binder.linkToDeath(linked, 0)
                recipient = linked
                true
            } catch (dead: android.os.RemoteException) {
                false
            }
        }

        override fun unlinkToDeath() {
            val linked = recipient ?: return
            recipient = null
            binder.unlinkToDeath(linked, 0)
        }

        override fun equals(other: Any?): Boolean = other is BinderToken && other.binder == binder

        override fun hashCode(): Int = binder.hashCode()
    }

    /**
     * Read-only (ADR-0019 amendment): whether [packageName] has a task, its own process, and other processes under its
     * uid. An app that isn't installed has none of them. A task list that doesn't show Lumen's own task was filtered by
     * the system, so the read fails rather than say "no task".
     */
    override fun runState(packageName: String?): Int {
        if (packageName == null || !AppRunStatePolicy.mayRead(packageName, ownPackage)) return AppRunStatePolicy.REPLY_REFUSED
        val info = applicationInfo(packageName) ?: return AppRunStatePolicy.encode(false, false, false)
        if (!AppRunStatePolicy.isReadableApp(info.uid)) return AppRunStatePolicy.REPLY_REFUSED
        val tasks = try {
            runningTasks()
        } catch (failure: Exception) {
            return AppRunStatePolicy.REPLY_FAILED
        }
        if (!AppRunStatePolicy.tasksVisible(tasks, ownPackage)) return AppRunStatePolicy.REPLY_FAILED
        val (app, child) = AppRunStatePolicy.processFlags(processes(), packageName, info.uid)
        return AppRunStatePolicy.encode(AppRunStatePolicy.hasTask(tasks, packageName), app, child)
    }

    /**
     * Read-only, like [runState]: the id of [packageName]'s newest task, so Lumen can bring a hosted game back to the
     * front without delivering its launch intent again (GameNative restarts its launch on a new LAUNCH_GAME intent).
     * Lumen moves the task itself (REORDER_TASKS, as the app in front); this only reads.
     */
    override fun taskIdOf(packageName: String?): Int {
        if (packageName == null || !AppRunStatePolicy.mayRead(packageName, ownPackage)) return AppRunStatePolicy.REPLY_REFUSED
        val info = applicationInfo(packageName) ?: return AppRunStatePolicy.REPLY_NO_TASK
        if (!AppRunStatePolicy.isReadableApp(info.uid)) return AppRunStatePolicy.REPLY_REFUSED
        return try {
            AppRunStatePolicy.taskIdOf(runningTasks(), packageName)
        } catch (failure: Exception) {
            AppRunStatePolicy.REPLY_FAILED
        }
    }

    /**
     * Save sync: the files in [path], an emulator's Android/data files folder or a folder in it ([AppDataPolicy]); null
     * when refused or missing. Links are left out, so nothing outside is reached through one.
     */
    override fun listAppData(path: String?): Array<String>? {
        val dir = appDataFile(path) ?: return null
        val children = dir.listFiles() ?: return null
        return children.asSequence()
            .filter { !java.nio.file.Files.isSymbolicLink(it.toPath()) }
            .take(AppDataPolicy.MAX_ENTRIES)
            .map { AppDataPolicy.encode(AppDataEntry(it.name, it.isDirectory, it.lastModified())) }
            .toList().toTypedArray()
    }

    /** Opens the file [path] ([AppDataPolicy]) to read, or to write (made or emptied first); null when refused. */
    override fun openAppData(path: String?, write: Boolean): android.os.ParcelFileDescriptor? {
        val file = appDataFile(path) ?: return null
        if (file.isDirectory) return null
        val mode = if (write) {
            android.os.ParcelFileDescriptor.MODE_WRITE_ONLY or android.os.ParcelFileDescriptor.MODE_CREATE or android.os.ParcelFileDescriptor.MODE_TRUNCATE
        } else {
            android.os.ParcelFileDescriptor.MODE_READ_ONLY
        }
        return try {
            android.os.ParcelFileDescriptor.open(file, mode)
        } catch (missing: java.io.FileNotFoundException) {
            null
        }
    }

    /** Makes the folder [path] ([AppDataPolicy]); true when it's there. */
    override fun makeAppDataFolder(path: String?): Boolean {
        val dir = appDataFile(path) ?: return false
        return dir.isDirectory || dir.mkdirs()
    }

    /** [path] when [AppDataPolicy] allows it and no link inside leads elsewhere; else null. */
    private fun appDataFile(path: String?): File? {
        if (path == null || !AppDataPolicy.allowed(path)) return null
        val file = File(path)
        val files = File(AppDataPolicy.filesOf(path.removePrefix(AppDataPolicy.ROOT).substringBefore('/')))
        // the nearest part that exists must resolve inside the files folder
        var existing: File? = file
        while (existing != null && !existing.exists()) existing = existing.parentFile
        val resolved = existing?.canonicalPath ?: return null
        val root = files.canonicalPath
        return file.takeIf { resolved == root || resolved.startsWith("$root/") || (!files.exists() && root.startsWith(resolved)) }
    }

    /**
     * D-4: puts Lumen's own accessibility service back in Android's enabled list (a force-stop of Lumen takes it out) and
     * turns Android's accessibility switch on. The component is Lumen's package and its fixed service class, never a
     * caller's value, and it must be an accessibility service of Lumen's package. Every other entry stays, in its order.
     */
    override fun enableOwnAccessibilityService(): Int {
        val component = OwnAccessibilityPolicy.component(ownPackage) ?: return OwnAccessibilityPolicy.REPLY_REFUSED
        if (!isOwnAccessibilityService()) return OwnAccessibilityPolicy.REPLY_REFUSED
        return try {
            val updated = OwnAccessibilityPolicy.withService(readSecure(OwnAccessibilityPolicy.ENABLED_SERVICES), component)
            val switchOff = readSecure(OwnAccessibilityPolicy.ACCESSIBILITY_ENABLED) != OwnAccessibilityPolicy.SWITCH_ON
            if (updated == null && !switchOff) return OwnAccessibilityPolicy.REPLY_ALREADY_ON
            if (updated != null) writeSecure(OwnAccessibilityPolicy.ENABLED_SERVICES, updated)
            if (switchOff) writeSecure(OwnAccessibilityPolicy.ACCESSIBILITY_ENABLED, OwnAccessibilityPolicy.SWITCH_ON)
            val listed = OwnAccessibilityPolicy.isListed(readSecure(OwnAccessibilityPolicy.ENABLED_SERVICES), component)
            if (listed) OwnAccessibilityPolicy.REPLY_ENABLED else OwnAccessibilityPolicy.REPLY_FAILED
        } catch (malformed: OwnAccessibilityPolicy.Malformed) {
            OwnAccessibilityPolicy.REPLY_REFUSED
        } catch (failure: Exception) {
            OwnAccessibilityPolicy.REPLY_FAILED
        }
    }

    /** Lumen's service exists in Lumen's package and only the system may bind it (an accessibility service). */
    private fun isOwnAccessibilityService(): Boolean = try {
        val info = packageManager.getServiceInfo(ComponentName(ownPackage, PrivilegedApi.OWN_ACCESSIBILITY_SERVICE), 0)
        info.packageName == ownPackage && info.permission == Manifest.permission.BIND_ACCESSIBILITY_SERVICE
    } catch (absent: PackageManager.NameNotFoundException) {
        false
    }

    /** A secure setting through the shell's own resolver (uid 2000 holds WRITE_SECURE_SETTINGS), or `settings` as root. */
    private fun readSecure(name: String): String? {
        val resolver = shellResolver
        if (resolver != null) {
            runCatching { return Settings.Secure.getString(resolver, name) }
        }
        val output = runSettings(listOf(SETTINGS_BINARY, "get", "secure", name)).trim()
        return output.takeUnless { it == "null" }
    }

    /**
     * Through the shell's resolver, else (or when that is refused) the `settings` command, which the shell uid may run:
     * on the device the resolver write is refused inside Shizuku's process (device check 2026-12-05: "the accessibility list
     * could not be written"), while `settings put secure` as the same uid works.
     */
    private fun writeSecure(name: String, value: String) {
        val resolver = shellResolver
        if (resolver != null) {
            val written = runCatching { Settings.Secure.putString(resolver, name, value) }.getOrDefault(false)
            if (written) return
        }
        runSettings(listOf(SETTINGS_BINARY, "put", "secure", name, value))
    }

    /** `settings` as argv (no shell), bounded like the snapshot reads. */
    private fun runSettings(argv: List<String>): String {
        val process = ProcessBuilder(argv).redirectErrorStream(true).start()
        try {
            process.outputStream.close()
            check(process.waitFor(COMMAND_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) { "settings exceeded $COMMAND_TIMEOUT_MILLIS ms" }
            val output = process.inputStream.use { it.readNBytes(OwnAccessibilityPolicy.MAX_VALUE_LENGTH + 1) }.toString(Charsets.UTF_8)
            check(process.exitValue() == 0) { "settings exited with ${process.exitValue()}" }
            return output
        } finally {
            process.destroyForcibly()
        }
    }

    /** Every task with a live activity, as the shell uid sees them (it holds REAL_GET_TASKS). */
    @Suppress("DEPRECATION")
    private fun runningTasks(): List<AppRunStatePolicy.TaskPackages> {
        val manager = activityManager ?: throw IllegalStateException("no ActivityManager")
        return manager.getRunningTasks(AppRunStatePolicy.MAX_TASKS).map { task ->
            AppRunStatePolicy.TaskPackages(
                base = task.baseActivity?.packageName,
                top = task.topActivity?.packageName,
                intent = task.baseIntent?.component?.packageName,
                id = task.taskId,
            )
        }
    }

    private fun applicationInfo(packageName: String): ApplicationInfo? = try {
        packageManager.getApplicationInfo(packageName, 0)
    } catch (absent: PackageManager.NameNotFoundException) {
        null
    }

    /** Every process in /proc by pid: its name (from cmdline) and its uid. Ones that end while being read are skipped. */
    private fun processes(): Map<Int, Pair<String, Int>> {
        val names = File(PROC).list() ?: return emptyMap()
        val result = HashMap<Int, Pair<String, Int>>()
        for (name in names) {
            val pid = name.toIntOrNull() ?: continue
            try {
                val cmdline = File("$PROC/$pid/cmdline").readBytes()
                if (cmdline.isEmpty()) continue
                result[pid] = AppFreezePolicy.processName(cmdline) to Os.stat("$PROC/$pid").st_uid
            } catch (gone: Exception) {
                continue
            }
        }
        return result
    }

    /** `am freeze|unfreeze --sticky <pid>` as argv, bounded by [AppFreezePolicy.COMMAND_TIMEOUT_MILLIS]. */
    private fun runFreeze(pid: Int, freeze: Boolean): Boolean {
        val argv = AppFreezePolicy.argv(pid, freeze)
        val process = ProcessBuilder(argv).redirectErrorStream(true).start()
        try {
            process.outputStream.close()
            if (!process.waitFor(AppFreezePolicy.COMMAND_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) return false
            return process.exitValue() == 0
        } finally {
            process.destroyForcibly()
        }
    }

    private fun read(key: SnapshotKey): String? {
        val read = SnapshotReads.of(key)
        val resolver = shellResolver
        return if (read is SnapshotRead.SystemSetting && resolver != null) {
            Settings.System.getString(resolver, read.name)
        } else {
            runFixedCommand(key)
        }
    }

    private fun runFixedCommand(key: SnapshotKey): String {
        val argv = SnapshotReads.of(key).argv
        val process = ProcessBuilder(argv).redirectErrorStream(true).start()
        try {
            process.outputStream.close()
            if (!process.waitFor(COMMAND_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) {
                throw IllegalStateException("${argv.first()} for $key exceeded $COMMAND_TIMEOUT_MILLIS ms")
            }
            val output = process.inputStream.use { it.readNBytes(MAX_OUTPUT_BYTES) }.toString(Charsets.UTF_8)
            val exitCode = process.exitValue()
            check(exitCode == 0) { "${argv.first()} for $key exited with $exitCode" }
            return output
        } finally {
            process.destroyForcibly()
        }
    }

    private companion object {
        const val SHELL_PACKAGE = "com.android.shell"
        const val SETTINGS_BINARY = "/system/bin/settings"
        const val PROC = "/proc"
        const val COMMAND_TIMEOUT_MILLIS = 2_000L
        const val MAX_OUTPUT_BYTES = 4_096
        const val RELEASE_DEADLINE_MILLIS = 6_000L
    }
}
