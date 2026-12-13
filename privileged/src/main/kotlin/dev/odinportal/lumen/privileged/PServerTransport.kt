package dev.odinportal.lumen.privileged

import android.annotation.SuppressLint
import android.os.IBinder
import android.os.Parcel

/** A read command whose text is derived only from a [SnapshotKey]; there is no String constructor. */
internal class PServerReadCommand private constructor(val key: SnapshotKey) {
    val text: String = SnapshotReads.of(key).argv.joinToString(" ")

    companion object {
        private val commands: Map<SnapshotKey, PServerReadCommand> =
            SnapshotKey.entries.associateWith(::PServerReadCommand)

        fun of(key: SnapshotKey): PServerReadCommand = commands.getValue(key)
    }
}

/**
 * A command that mutates state (an app cgroup freeze, ADR-0021), whose text is built only from validated inputs — a
 * package name matched to [AppFreezePolicy]'s strict pattern, or an integers-only app uid. There is no public String
 * constructor, so no caller text ever reaches PServer.
 */
internal class PServerExecCommand private constructor(val text: String) {
    companion object {
        fun resolveCgroup(packageName: String) = PServerExecCommand(AppCgroupFreeze.resolveCommand(packageName))
        fun taskOf(packageName: String) = PServerExecCommand(AppTaskLookup.command(packageName))
        fun gameNativeContainer() = PServerExecCommand(GameNativeContainer.COMMAND)
        fun freeze(uid: String, freeze: Boolean) = PServerExecCommand(AppCgroupFreeze.freezeCommand(uid, freeze))
        fun setHomeProtection(on: Boolean) = PServerExecCommand(HomeButtonProtection.setCommand(on))
        fun readHomeProtection() = PServerExecCommand(HomeButtonProtection.readCommand())
        fun radio(radio: QuickRadio, on: Boolean) = PServerExecCommand(DeviceQuickSettings.radioCommand(radio, on))
        fun readTuning() = PServerExecCommand(DeviceQuickSettings.readCommand())
        fun readMoreTuning() = PServerExecCommand(DeviceQuickSettings.readMoreCommand())
        fun readLastTuning() = PServerExecCommand(DeviceQuickSettings.readLastCommand())
        fun readFourthTuning() = PServerExecCommand(DeviceQuickSettings.readFourthCommand())
        fun readLights() = PServerExecCommand(DeviceQuickSettings.readLightsCommand())
        fun readVitals() = PServerExecCommand(DeviceQuickSettings.vitalsCommand())
        fun readPerf() = PServerExecCommand(DeviceQuickSettings.perfCommand())
        fun airplaneMode(on: Boolean) = PServerExecCommand(DeviceQuickSettings.airplaneModeCommand(on))
        fun readAirplaneMode() = PServerExecCommand(DeviceQuickSettings.AIRPLANE_MODE_READ)
        fun batterySaver(on: Boolean) = PServerExecCommand(DeviceQuickSettings.batterySaverCommand(on))
        fun readBatterySaver() = PServerExecCommand(DeviceQuickSettings.BATTERY_SAVER_READ)
        fun readWifiName() = PServerExecCommand(DeviceQuickSettings.WIFI_NAME_READ)
        fun reboot() = PServerExecCommand(DeviceQuickSettings.REBOOT_COMMAND)
        fun shutdown() = PServerExecCommand(DeviceQuickSettings.SHUTDOWN_COMMAND)
        fun screenshot() = PServerExecCommand(DeviceQuickSettings.SCREENSHOT_COMMAND)
        fun odinChoice(choice: DeviceChoice, value: Int) = DeviceQuickSettings.choiceCommand(choice, value)?.let(::PServerExecCommand)
        fun performanceMode(mode: Int) = DeviceQuickSettings.performanceModeCommand(mode)?.let(::PServerExecCommand)
        fun refreshRate(hz: Int) = DeviceQuickSettings.refreshRateCommand(hz)?.let(::PServerExecCommand)
        fun odinSwitch(switch: DeviceSwitch, on: Boolean) = PServerExecCommand(DeviceQuickSettings.switchCommand(switch, on))
        fun lightBrightness(tenths: Int) = DeviceQuickSettings.lightBrightnessCommand(tenths)?.let(::PServerExecCommand)
        fun lightFrames(frames: List<Int>, enableFirst: Boolean, disableAfter: Boolean) =
            DeviceQuickSettings.lightFramesCommand(frames, enableFirst, disableAfter)?.let(::PServerExecCommand)
        fun fanMode(mode: Int) = DeviceQuickSettings.fanModeCommand(mode)?.let(::PServerExecCommand)
        fun vibration(tenths: Int) = DeviceQuickSettings.vibrationCommand(tenths)?.let(::PServerExecCommand)
        fun grantQuickSettings(packageName: String) = DeviceQuickSettings.grantCommand(packageName)?.let(::PServerExecCommand)
    }
}

internal interface PServerTransport {
    fun isServicePresent(): Boolean
    fun read(command: PServerReadCommand): String?
    fun exec(command: PServerExecCommand): String?
}

/**
 * Client for AYN's stock `PServerBinder` service. Wire format (no interface token): int32 string
 * count, the command as a UTF-16 string, then "1" to request captured output; transaction code 0,
 * synchronous. The reply is a byte array of the command output. The service is resolved on every
 * call through the non-blocking `checkService`, so a restarted service is never held stale.
 * Service lookup and parcel layout adapted from ClusterTune 1.5.0 (MIT), see privileged/NOTICE.
 */
internal class BinderPServerTransport : PServerTransport {
    override fun isServicePresent(): Boolean = lookup()?.isBinderAlive == true

    override fun read(command: PServerReadCommand): String? = run(command.text)

    override fun exec(command: PServerExecCommand): String? = run(command.text)

    private fun run(commandText: String): String? {
        val service = lookup() ?: throw PrivilegedFailure.Unavailable("PServer service is not registered")
        val request = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            request.writeInt(2)
            request.writeString(commandText)
            request.writeString(CAPTURE_OUTPUT)
            if (!service.transact(TRANSACTION_RUN, request, reply, 0)) {
                throw PrivilegedFailure.InvalidReply("PServer rejected the transaction")
            }
            return reply.createByteArray()?.toString(Charsets.UTF_8)
        } finally {
            reply.recycle()
            request.recycle()
        }
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun lookup(): IBinder? {
        val serviceManager = Class.forName("android.os.ServiceManager")
        val checkService = serviceManager.getMethod("checkService", String::class.java)
        return checkService.invoke(null, SERVICE_NAME) as? IBinder
    }

    companion object {
        const val SERVICE_NAME = "PServerBinder"
        const val TRANSACTION_RUN = 0
        const val CAPTURE_OUTPUT = "1"
    }
}
