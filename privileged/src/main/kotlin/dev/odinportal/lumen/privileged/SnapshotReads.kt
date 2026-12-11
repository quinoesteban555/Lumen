package dev.odinportal.lumen.privileged

object PrivilegedApi {
    const val VERSION = 6
    const val BACKEND_SHIZUKU = "shizuku"
    const val BACKEND_PSERVER = "pserver"

    /** Lumen's accessibility service (the app's `launch.GameScreenService`), the only one the privileged service turns on. */
    const val OWN_ACCESSIBILITY_SERVICE = "dev.odinportal.lumen.home.launch.GameScreenService"
}

internal sealed class SnapshotRead {
    abstract val argv: List<String>

    class SystemSetting internal constructor(val name: String) : SnapshotRead() {
        override val argv: List<String> = listOf(SnapshotReads.SETTINGS_BINARY, "get", "system", name)
    }

    class Command internal constructor(override val argv: List<String>) : SnapshotRead()
}

internal object SnapshotReads {
    const val SETTINGS_BINARY = "/system/bin/settings"
    const val DUMPSYS_BINARY = "/system/bin/dumpsys"

    private val reads: Map<SnapshotKey, SnapshotRead> = SnapshotKey.entries.associateWith(::define)

    fun of(key: SnapshotKey): SnapshotRead = reads.getValue(key)

    private fun define(key: SnapshotKey): SnapshotRead = when (key) {
        SnapshotKey.MIN_REFRESH_RATE -> SnapshotRead.SystemSetting("min_refresh_rate")
        SnapshotKey.PEAK_REFRESH_RATE -> SnapshotRead.SystemSetting("peak_refresh_rate")
        SnapshotKey.FAN_MODE -> SnapshotRead.SystemSetting("fan_mode")
        SnapshotKey.PERFORMANCE_MODE -> SnapshotRead.SystemSetting("performance_mode")
        SnapshotKey.CHARGING_SEPARATION -> SnapshotRead.SystemSetting("is_charging_separation")
        SnapshotKey.SCREEN_BRIGHTNESS -> SnapshotRead.SystemSetting("screen_brightness")
        SnapshotKey.DEVICE_IDLE_ENABLED -> SnapshotRead.Command(listOf(DUMPSYS_BINARY, "deviceidle", "enabled"))
    }
}

internal object SnapshotValues {
    const val MAX_VALUE_LENGTH = 64

    fun decode(raw: String?): String? {
        if (raw == null) return null
        val value = raw.trim()
        if (value.isEmpty() || value == "null") return null
        if (value.length > MAX_VALUE_LENGTH) {
            throw PrivilegedFailure.InvalidReply("value longer than $MAX_VALUE_LENGTH characters")
        }
        if (value.any { it < ' ' || it > '~' }) {
            throw PrivilegedFailure.InvalidReply("value contains non-printable characters")
        }
        return value
    }

    fun decodeSnapshot(raw: Map<String, String?>, capturedAtMillis: Long): DeviceSnapshot {
        val keysByName = SnapshotKey.entries.associateBy { it.name }
        val unknown = raw.keys.filter { it !in keysByName }
        if (unknown.isNotEmpty()) throw PrivilegedFailure.InvalidReply("unknown keys $unknown")
        val missing = SnapshotKey.entries.filter { it.name !in raw }
        if (missing.isNotEmpty()) throw PrivilegedFailure.InvalidReply("missing keys $missing")
        val values = SnapshotKey.entries.associateWith { decode(raw.getValue(it.name)) }
        return DeviceSnapshot(values, capturedAtMillis)
    }
}
