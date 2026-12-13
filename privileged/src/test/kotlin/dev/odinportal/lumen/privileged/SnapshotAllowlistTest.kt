package dev.odinportal.lumen.privileged

import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SnapshotAllowlistTest {
    private val expectedArgv = mapOf(
        SnapshotKey.MIN_REFRESH_RATE to listOf("/system/bin/settings", "get", "system", "min_refresh_rate"),
        SnapshotKey.PEAK_REFRESH_RATE to listOf("/system/bin/settings", "get", "system", "peak_refresh_rate"),
        SnapshotKey.FAN_MODE to listOf("/system/bin/settings", "get", "system", "fan_mode"),
        SnapshotKey.PERFORMANCE_MODE to listOf("/system/bin/settings", "get", "system", "performance_mode"),
        SnapshotKey.CHARGING_SEPARATION to listOf("/system/bin/settings", "get", "system", "is_charging_separation"),
        SnapshotKey.SCREEN_BRIGHTNESS to listOf("/system/bin/settings", "get", "system", "screen_brightness"),
        SnapshotKey.DEVICE_IDLE_ENABLED to listOf("/system/bin/dumpsys", "deviceidle", "enabled"),
    )

    @Test
    fun everyKeyMapsToItsFixedArgv() {
        assertEquals(SnapshotKey.entries.toSet(), expectedArgv.keys)
        for (key in SnapshotKey.entries) {
            assertEquals(key.name, expectedArgv.getValue(key), SnapshotReads.of(key).argv)
        }
    }

    @Test
    fun argvTokensContainNoShellSyntaxAndUseAbsoluteBinaries() {
        val safeToken = Regex("[a-z0-9_/]+")
        for (key in SnapshotKey.entries) {
            val argv = SnapshotReads.of(key).argv
            assertTrue(key.name, argv.first().startsWith("/system/bin/"))
            argv.forEach { token -> assertTrue("$key: '$token'", safeToken.matches(token)) }
        }
    }

    @Test
    fun pserverCommandIsTheJoinedArgvAndFitsTheInlineLimit() {
        for (key in SnapshotKey.entries) {
            val command = PServerReadCommand.of(key)
            assertEquals(key, command.key)
            assertEquals(expectedArgv.getValue(key).joinToString(" "), command.text)
            assertTrue(command.text.toByteArray(Charsets.UTF_8).size < 255)
        }
    }

    @Test
    fun settingsKeysAreTheOnesTheInProcessReaderUses() {
        val settings = SnapshotKey.entries.associateWith { (SnapshotReads.of(it) as? SnapshotRead.SystemSetting)?.name }
        assertEquals("min_refresh_rate", settings[SnapshotKey.MIN_REFRESH_RATE])
        assertEquals("is_charging_separation", settings[SnapshotKey.CHARGING_SEPARATION])
        assertNull(settings[SnapshotKey.DEVICE_IDLE_ENABLED])
    }

    @Test
    fun noCommandSurfaceAcceptsAString() {
        val surfaces = listOf(
            PServerTransport::class.java,
            ILumenPrivileged::class.java,
            PServerReadCommand::class.java,
            PServerReadCommand.Companion::class.java,
            PrivilegedGateway::class.java,
        )
        // ADR-0019: a package name, validated inside the service (AppFreezePolicyTest, AppRunStatePolicyTest); never
        // sent to PServer
        val packageNameOps = setOf("freezeApp", "unfreezeApp", "runState", "readRunState", "taskIdOf")
        // save sync: a path in an emulator's Android/data files folder, checked inside the service (AppDataPolicyTest);
        // Shizuku only, never sent to PServer
        val appDataOps = setOf("listAppData", "openAppData", "makeAppDataFolder", "readAppData", "writeAppData")
        for (surface in surfaces) {
            val methods = surface.declaredMethods.filter { !Modifier.isPrivate(it.modifiers) && !it.isSynthetic }
            for (method in methods) {
                if (surface != PServerTransport::class.java && (method.name in packageNameOps || method.name in appDataOps)) continue
                if (method.parameterTypes.any { it == String::class.java || it == List::class.java }) {
                    fail("${surface.simpleName}.${method.name} accepts a String or List")
                }
            }
        }
        val publicCommandConstructors = PServerReadCommand::class.java.declaredConstructors
            .filter { Modifier.isPublic(it.modifiers) }
        assertTrue(publicCommandConstructors.isEmpty())
    }

    @Test
    fun aidlInterfaceIsTheAllowlist() {
        val methods = ILumenPrivileged::class.java.declaredMethods.map { it.name }.toSet()
        assertEquals(
            setOf("info", "readSnapshot", "attach", "freezeApp", "unfreezeApp", "runState", "taskIdOf", "enableOwnAccessibilityService", "destroy",
                "listAppData", "openAppData", "makeAppDataFolder",
            ),
            methods,
        )
        // D-4: the caller names nothing; the component is computed inside the service
        assertTrue(ILumenPrivileged::class.java.getMethod("enableOwnAccessibilityService").parameterCount == 0)
    }

    @Test
    fun valueDecodingRejectsHostileOutput() {
        assertNull(SnapshotValues.decode(null))
        assertNull(SnapshotValues.decode("null\n"))
        assertNull(SnapshotValues.decode("  "))
        assertEquals("120.0", SnapshotValues.decode(" 120.0\n"))
        assertInvalid { SnapshotValues.decode("1\u001b[2J") }
        assertInvalid { SnapshotValues.decode("x".repeat(SnapshotValues.MAX_VALUE_LENGTH + 1)) }
    }

    @Test
    fun snapshotDecodingRequiresExactlyTheKnownKeys() {
        val complete = SnapshotKey.entries.associate { it.name to "1" }
        val snapshot = SnapshotValues.decodeSnapshot(complete, capturedAtMillis = 42)
        assertEquals(SnapshotKey.entries.toSet(), snapshot.values.keys)
        assertEquals(42L, snapshot.capturedAtMillis)
        assertInvalid { SnapshotValues.decodeSnapshot(complete + ("secure.adb_enabled" to "1"), 0) }
        assertInvalid { SnapshotValues.decodeSnapshot(complete - SnapshotKey.FAN_MODE.name, 0) }
    }

    private fun assertInvalid(block: () -> Unit) {
        try {
            block()
            fail("expected InvalidReply")
        } catch (expected: PrivilegedFailure.InvalidReply) {
            return
        }
    }
}
