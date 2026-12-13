package dev.odinportal.lumen.privileged

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.DeadObjectException
import android.os.IBinder
import rikka.shizuku.Shizuku

internal interface ShizukuEvents {
    fun onBinderReceived()
    fun onBinderDead()
    fun onPermissionResult(requestCode: Int, granted: Boolean)
}

internal interface ServiceBinding {
    fun unbind()
}

internal interface PrivilegedServiceClient {
    val isAlive: Boolean
    fun attach()
    fun info(): ServiceInfo
    fun readSnapshot(): Map<String, String?>
    fun freezeApp(packageName: String): Int
    fun unfreezeApp(packageName: String): Int
    fun runState(packageName: String): Int
    fun taskIdOf(packageName: String): Int
    fun listAppData(path: String): List<String>?
    fun openAppData(path: String, write: Boolean): android.os.ParcelFileDescriptor?
    fun makeAppDataFolder(path: String): Boolean
    fun enableOwnAccessibilityService(): Int
    fun destroy()
    fun linkToDeath(onDeath: () -> Unit): Boolean
    fun unlinkToDeath()
}

internal interface ShizukuBridge {
    fun isManagerInstalled(): Boolean
    fun isBinderAlive(): Boolean
    fun serverVersion(): Int
    fun hasPermission(): Boolean
    fun requestPermission(requestCode: Int)
    fun registerListeners(events: ShizukuEvents)
    fun unregisterListeners()
    fun bindService(onConnected: (PrivilegedServiceClient) -> Unit, onLost: (String) -> Unit): ServiceBinding
}

internal class RikkaShizukuBridge(private val context: Context) : ShizukuBridge {
    @Volatile private var events: ShizukuEvents? = null

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener { events?.onBinderReceived() }
    private val binderDeadListener = Shizuku.OnBinderDeadListener { events?.onBinderDead() }
    private val permissionResultListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        events?.onPermissionResult(requestCode, grantResult == PackageManager.PERMISSION_GRANTED)
    }

    override fun isManagerInstalled(): Boolean = try {
        context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
        true
    } catch (absent: PackageManager.NameNotFoundException) {
        false
    }

    override fun isBinderAlive(): Boolean = Shizuku.pingBinder()

    override fun serverVersion(): Int = if (Shizuku.isPreV11()) 0 else Shizuku.getVersion()

    override fun hasPermission(): Boolean = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED

    override fun requestPermission(requestCode: Int) = Shizuku.requestPermission(requestCode)

    override fun registerListeners(events: ShizukuEvents) {
        this.events = events
        Shizuku.addBinderReceivedListener(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)
    }

    override fun unregisterListeners() {
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        events = null
    }

    override fun bindService(
        onConnected: (PrivilegedServiceClient) -> Unit,
        onLost: (String) -> Unit,
    ): ServiceBinding {
        val args = Shizuku.UserServiceArgs(ComponentName(context.packageName, LumenPrivilegedService::class.java.name))
            .daemon(false)
            .processNameSuffix(PROCESS_SUFFIX)
            .tag(SERVICE_TAG)
            .version(serviceVersion())
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (service == null || !service.pingBinder()) {
                    onLost("Shizuku returned no live privileged service binder")
                } else {
                    onConnected(AidlPrivilegedServiceClient(service))
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                onLost("Shizuku disconnected the privileged service")
            }
        }
        Shizuku.bindUserService(args, connection)
        return object : ServiceBinding {
            override fun unbind() {
                if (Shizuku.pingBinder()) Shizuku.unbindUserService(args, connection, true)
            }
        }
    }

    private fun serviceVersion(): Int {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return userServiceVersion(info.longVersionCode, info.lastUpdateTime, PrivilegedApi.VERSION)
    }

    companion object {
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        const val PROCESS_SUFFIX = "priv"
        const val SERVICE_TAG = "lumen-priv"

        /**
         * Shizuku hands a new Lumen process the helper it already runs for this tag when the version matches, and replaces
         * it (its destroy, then a fresh start) when it doesn't. The version changes with every install (dev builds all
         * have versionCode 1) and with the service API, so a helper is reused only while it runs this install's code.
         */
        internal fun userServiceVersion(versionCode: Long, lastUpdateTime: Long, apiVersion: Int): Int =
            (31 * (31 * versionCode.hashCode() + lastUpdateTime.hashCode()) + apiVersion) and Int.MAX_VALUE
    }
}

internal class AidlPrivilegedServiceClient(private val binder: IBinder) : PrivilegedServiceClient {
    private val service: ILumenPrivileged = ILumenPrivileged.Stub.asInterface(binder)
    private val clientToken = Binder()
    @Volatile private var deathRecipient: IBinder.DeathRecipient? = null

    override val isAlive: Boolean get() = binder.isBinderAlive

    override fun attach() = service.attach(clientToken)

    override fun info(): ServiceInfo = service.info() ?: throw PrivilegedFailure.InvalidReply("info() returned null")

    override fun readSnapshot(): Map<String, String?> {
        val bundle = service.readSnapshot() ?: throw PrivilegedFailure.InvalidReply("readSnapshot() returned null")
        return bundle.keySet().associateWith { bundle.getString(it) }
    }

    override fun freezeApp(packageName: String): Int = service.freezeApp(packageName)

    override fun unfreezeApp(packageName: String): Int = service.unfreezeApp(packageName)

    override fun runState(packageName: String): Int = service.runState(packageName)

    override fun taskIdOf(packageName: String): Int = service.taskIdOf(packageName)

    override fun listAppData(path: String): List<String>? = service.listAppData(path)?.toList()

    override fun openAppData(path: String, write: Boolean): android.os.ParcelFileDescriptor? = service.openAppData(path, write)

    override fun makeAppDataFolder(path: String): Boolean = service.makeAppDataFolder(path)

    override fun enableOwnAccessibilityService(): Int = service.enableOwnAccessibilityService()

    override fun destroy() {
        try {
            service.destroy()
        } catch (alreadyDead: DeadObjectException) {
            return
        }
    }

    override fun linkToDeath(onDeath: () -> Unit): Boolean {
        val recipient = IBinder.DeathRecipient { onDeath() }
        return try {
            binder.linkToDeath(recipient, 0)
            deathRecipient = recipient
            true
        } catch (dead: android.os.RemoteException) {
            false
        }
    }

    override fun unlinkToDeath() {
        val recipient = deathRecipient ?: return
        deathRecipient = null
        binder.unlinkToDeath(recipient, 0)
    }
}
