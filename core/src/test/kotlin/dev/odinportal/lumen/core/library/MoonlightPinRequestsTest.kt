package dev.odinportal.lumen.core.library

import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageInfo
import android.content.pm.ShortcutInfo
import dev.odinportal.lumen.core.db.LumenDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MoonlightPinRequestsTest {
    private val hostUuid = "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0"
    private val context get() = RuntimeEnvironment.getApplication()
    private lateinit var db: LumenDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var library: AndroidLibraryRepository

    @Before
    fun setUp() {
        db = LumenDatabase.createInMemory(context)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        library = AndroidLibraryRepository(context = context, database = db, scope = scope, sources = emptyList(), clock = { 1L })
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    @Test
    fun fieldsOfReadsTheShortcutIntentExtras() {
        val intent = Intent(Intent.ACTION_VIEW)
            .setClassName(Integrations.MOONLIGHT_PACKAGE, Integrations.MOONLIGHT_TRAMPOLINE)
            .putExtra("UUID", hostUuid)
            .putExtra("Name", "Desk PC")
            .putExtra("AppId", "5")
            .putExtra("AppName", "Desktop")
            .putExtra("HDR", true)
        val shortcut = ShortcutInfo.Builder(context, "${hostUuid}5").setShortLabel("Desktop (Desk PC)").setIntent(intent).build()

        val app = MoonlightSource.parseShortcut(MoonlightSource.fieldsOf(shortcut))

        assertEquals(MoonlightSource.PinnedApp(hostUuid, "Desk PC", "5", "Desktop", hdr = true), app)
    }

    @Test
    fun discoveryWithoutShortcutHostPermissionFailsInsteadOfReportingNoGames() = runBlocking {
        shadowOf(context.packageManager).installPackage(PackageInfo().apply { packageName = Integrations.MOONLIGHT_PACKAGE })
        shadowOf(context.getSystemService(LauncherApps::class.java)).setHasShortcutHostPermission(false)

        val result = runCatching { MoonlightSource(context).discover() }

        assertTrue(result.exceptionOrNull() is MoonlightNotShortcutHostException)
    }

    @Test
    fun acceptedMoonlightGameShortcutIsAddedToTheLibrary() = runBlocking {
        val request = FakeRequest(fields(Integrations.MOONLIGHT_PACKAGE, extras = gameExtras(hdr = true)))

        val result = MoonlightPinRequests.accept(request, library)

        val id = GameIds.moonlight(hostUuid, "7")
        assertEquals(MoonlightPinResult.Added(id), result)
        assertTrue(request.accepted)
        val stored = db.gameDao().get(id)!!
        assertFalse(stored.manual)
        assertEquals("true", stored.launchExtras["HDR"])
        assertEquals("Cyberpunk", stored.title)
    }

    /** Another app's shortcut (a Switch port's from Peanuts Native) is a game of its own (user, 2026-12-07). */
    @Test
    fun anotherAppsShortcutIsAddedAsAGameOfItsOwn() = runBlocking {
        val request = FakeRequest(MoonlightSource.ShortcutFields("dev.nxnative.android.peanuts", "0100F43008C44000", "Pokemon Legends Z-A", emptyMap()))

        val result = MoonlightPinRequests.accept(request, library)

        assertTrue(request.accepted)
        val id = GameIds.shortcut("dev.nxnative.android.peanuts", "0100F43008C44000")
        assertEquals(MoonlightPinResult.Added(id), result)
        val stored = db.gameDao().get(id)!!
        assertEquals("Pokemon Legends Z-A", stored.title)
        assertEquals("0100F43008C44000", stored.launchExtras[PinnedShortcuts.EXTRA_SHORTCUT_ID])
        assertNull(db.gameDao().get(GameIds.moonlight(hostUuid, "7")))
    }

    @Test
    fun moonlightHostShortcutIsRejectedWithoutAccepting() = runBlocking {
        val request = FakeRequest(fields(Integrations.MOONLIGHT_PACKAGE, id = hostUuid, extras = mapOf("UUID" to hostUuid)))

        val result = MoonlightPinRequests.accept(request, library)

        assertTrue(result is MoonlightPinResult.Rejected)
        assertFalse(request.accepted)
    }

    @Test
    fun refusedOrInvalidRequestAddsNothing() = runBlocking {
        val refused = FakeRequest(fields(Integrations.MOONLIGHT_PACKAGE, extras = gameExtras(hdr = false)), acceptResult = false)
        val invalid = FakeRequest(fields(Integrations.MOONLIGHT_PACKAGE, extras = gameExtras(hdr = false)), isValid = false)

        assertTrue(MoonlightPinRequests.accept(refused, library) is MoonlightPinResult.Rejected)
        assertTrue(MoonlightPinRequests.accept(invalid, library) is MoonlightPinResult.Rejected)
        assertFalse(invalid.accepted)
        assertNull(db.gameDao().get(GameIds.moonlight(hostUuid, "7")))
    }

    private fun gameExtras(hdr: Boolean) =
        mapOf("UUID" to hostUuid, "Name" to "Desk PC", "AppId" to "7", "AppName" to "Cyberpunk", "HDR" to hdr.toString())

    private fun fields(packageName: String, id: String = "${hostUuid}7", extras: Map<String, String>) =
        MoonlightSource.ShortcutFields(packageName, id, "Cyberpunk (Desk PC)", extras)

    private class FakeRequest(
        override val shortcut: MoonlightSource.ShortcutFields?,
        override val isValid: Boolean = true,
        private val acceptResult: Boolean = true,
    ) : PinShortcutRequest {
        var accepted = false

        override fun accept(): Boolean {
            accepted = true
            return acceptResult
        }
    }
}
