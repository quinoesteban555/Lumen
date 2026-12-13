@file:Suppress("DEPRECATION")

package dev.odinportal.lumen.core.launch

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageInfo
import dev.odinportal.lumen.core.library.GameEntry
import dev.odinportal.lumen.core.library.Emulation
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.library.MoonlightSource
import dev.odinportal.lumen.core.library.PeanutsTitle
import dev.odinportal.lumen.core.session.SessionTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LaunchIntentsTest {
    @Test
    fun nativeGameStartsItsLauncherActivityInANewTask() {
        val component = ComponentName("com.example.game", "com.example.game.MainActivity")
        val intent = LaunchIntents.build(game(GameSource.ANDROID_NATIVE, "com.example.game", component = component))

        assertEquals(Intent.ACTION_MAIN, intent.action)
        assertTrue(intent.hasCategory(Intent.CATEGORY_LAUNCHER))
        assertEquals(component, intent.component)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun gameNativeUsesLaunchGameWithIntAppId() {
        val intent = LaunchIntents.build(
            game(GameSource.GAMENATIVE, "app.gamenative", extras = mapOf("app_id" to "1687950", "game_source" to "STEAM")),
        )

        assertEquals("app.gamenative.LAUNCH_GAME", intent.action)
        assertEquals(ComponentName("app.gamenative", "app.gamenative.MainActivity"), intent.component)
        assertEquals(1687950, intent.extras!!.get("app_id"))
        assertEquals("STEAM", intent.getStringExtra("game_source"))
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun gameNativeWithoutNumericIdIsRejected() {
        val game = game(GameSource.GAMENATIVE, "app.gamenative", extras = mapOf("app_id" to "abc", "game_source" to "GOG"))

        assertThrows(IllegalArgumentException::class.java) { LaunchIntents.build(game) }
    }

    @Test
    fun gameNativeDeepLinkMatchesCopyLaunchLink() {
        assertEquals(
            "gamenative://run?appid=1687950&gamesource=STEAM",
            LaunchIntents.gameNativeDeepLink(1687950, "STEAM").toString(),
        )
    }

    @Test
    fun moonlightUsesShortcutTrampolineWithStringIdsAndBooleanHdr() {
        val discovered = MoonlightSource.entry("0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0", "Desk PC", "881448767", "Steam", hdr = true)
        val intent = LaunchIntents.build(
            game(GameSource.MOONLIGHT, "com.limelight", extras = discovered.launchExtras),
        )

        assertEquals(ComponentName("com.limelight", "com.limelight.ShortcutTrampoline"), intent.component)
        assertEquals("0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0", intent.extras!!.get("UUID"))
        assertEquals("Desk PC", intent.extras!!.get("Name"))
        assertEquals("881448767", intent.extras!!.get("AppId"))
        assertEquals("Steam", intent.extras!!.get("AppName"))
        assertEquals(true, intent.extras!!.get("HDR"))
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun moonlightWithoutHostIsRejected() {
        val game = game(GameSource.MOONLIGHT, "com.limelight", extras = mapOf("AppId" to "1"))

        assertThrows(IllegalArgumentException::class.java) { LaunchIntents.build(game) }
    }

    @Test
    fun droidDeckUsesDocumentedLaunchGameWithStringAppId() {
        val intent = LaunchIntents.build(
            game(GameSource.DROIDDECK, "com.droiddeck.launcher", extras = mapOf("app_id" to "18446744073709551615")),
        )

        assertEquals("com.droiddeck.launcher.LAUNCH_GAME", intent.action)
        assertEquals(ComponentName("com.droiddeck.launcher", "com.droiddeck.launcher.FrontEndActivity"), intent.component)
        assertEquals("18446744073709551615", intent.extras!!.get("app_id"))
        assertEquals("STEAM", intent.getStringExtra("game_source"))
    }

    @Test
    fun launcherReportsMissingProviderAndRecordsNoSession() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).checkActivities(true)
        val tracker = RecordingTracker()
        val launcher = AndroidGameLauncher(app, tracker, CoroutineScope(Dispatchers.Unconfined)) { 42L }
        val game = game(GameSource.MOONLIGHT, "com.limelight", extras = mapOf("UUID" to "u", "AppId" to "1"))

        val result = launcher.launch(game)

        assertTrue(result is LaunchResult.Failed)
        assertTrue((result as LaunchResult.Failed).reason.contains("Moonlight"))
        assertTrue(tracker.launches.isEmpty())
    }

    @Test
    fun launcherStartsActivityAndOpensSession() {
        val app = RuntimeEnvironment.getApplication()
        val tracker = RecordingTracker()
        val launcher = AndroidGameLauncher(app, tracker, CoroutineScope(Dispatchers.Unconfined)) { 42L }
        val game = game(GameSource.GAMENATIVE, "app.gamenative", extras = mapOf("app_id" to "10", "game_source" to "STEAM"))

        val result = launcher.launch(game)

        assertEquals(LaunchResult.Started, result)
        assertEquals("app.gamenative.LAUNCH_GAME", shadowOf(app).nextStartedActivity.action)
        assertEquals(listOf(game.id to 42L), tracker.launches)
    }

    @Test
    fun aGameStartedFromTheSecondScreenOpensOnTheMainScreen() {
        val app = RuntimeEnvironment.getApplication()
        val tracker = RecordingTracker()
        val launcher = AndroidGameLauncher(app, tracker, CoroutineScope(Dispatchers.Unconfined), launchDisplayId = { GameDisplay.launchDisplay(2, false) }) { 42L }

        launcher.launch(game(GameSource.GAMENATIVE, "app.gamenative", extras = mapOf("app_id" to "10", "game_source" to "STEAM")))

        val started = shadowOf(app).nextStartedActivityForResult
        assertEquals(android.view.Display.DEFAULT_DISPLAY, started.options.getInt("android.activity.launchDisplayId", -1))
    }

    @Test
    fun onTheMainScreenTheLaunchCarriesNoDisplay() {
        val app = RuntimeEnvironment.getApplication()
        val launcher = AndroidGameLauncher(app, RecordingTracker(), CoroutineScope(Dispatchers.Unconfined), launchDisplayId = { GameDisplay.launchDisplay(0, false) }) { 42L }

        launcher.launch(game(GameSource.GAMENATIVE, "app.gamenative", extras = mapOf("app_id" to "10", "game_source" to "STEAM")))

        assertEquals(null, shadowOf(app).nextStartedActivityForResult.options)
    }

    @Test
    fun theGameDisplayIsTheMainOneOnlyFromABuiltInSecondScreen() {
        assertEquals(null, GameDisplay.launchDisplay(android.view.Display.DEFAULT_DISPLAY, lumenOnPresentationDisplay = false))
        assertEquals(android.view.Display.DEFAULT_DISPLAY, GameDisplay.launchDisplay(2, lumenOnPresentationDisplay = false))
        // an external screen showing Lumen keeps its games
        assertEquals(null, GameDisplay.launchDisplay(3, lumenOnPresentationDisplay = true))
        assertTrue(GameDisplay.gameOnMainDisplay(0, false))
        assertTrue(GameDisplay.gameOnMainDisplay(2, false))
        assertFalse(GameDisplay.gameOnMainDisplay(3, true))
    }

    /** With Lumen's second screen up, a game from the main display names it: Android could pick the second screen. */
    @Test
    fun theSecondScreenKeepsGamesOnTheMainDisplay() {
        assertEquals(android.view.Display.DEFAULT_DISPLAY, GameDisplay.launchDisplay(android.view.Display.DEFAULT_DISPLAY, false, secondScreenShown = true))
        assertEquals(null, GameDisplay.launchDisplay(android.view.Display.DEFAULT_DISPLAY, false, secondScreenShown = false))
        assertEquals(android.view.Display.DEFAULT_DISPLAY, GameDisplay.launchDisplay(2, false, secondScreenShown = true))
        assertEquals(null, GameDisplay.launchDisplay(3, true, secondScreenShown = true))
    }

    @Test
    fun launcherTurnsMalformedEntryIntoFailure() {
        val tracker = RecordingTracker()
        val launcher = AndroidGameLauncher(RuntimeEnvironment.getApplication(), tracker, CoroutineScope(Dispatchers.Unconfined))

        val result = launcher.launch(game(GameSource.DROIDDECK, "com.droiddeck.launcher"))

        assertTrue(result is LaunchResult.Failed)
        assertTrue(tracker.launches.isEmpty())
    }



    @Test
    fun resumingARomBringsTheEmulatorBackWithoutClearingItsTask() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = "com.retroarch.aarch64" })
        val rom = game(
            GameSource.EMULATION,
            "com.retroarch.aarch64",
            extras = mapOf(
                Emulation.EXTRA_SYSTEM to "nes",
                Emulation.EXTRA_DOCUMENT_ID to "primary:ROMs/nes/nova.nes",
                Emulation.EXTRA_DOCUMENT_URI to "content://com.android.externalstorage.documents/document/primary%3AROMs%2Fnes%2Fnova.nes",
            ),
        )
        val clear = Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP

        val launch = LaunchIntents.build(rom, app.packageManager)
        val resume = LaunchIntents.resume(rom, app.packageManager)

        assertEquals(clear, launch.flags and clear)
        assertEquals(0, resume.flags and clear)
        assertTrue(resume.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(launch.filterEquals(resume))
    }

    /** A ROM starts in the emulator discovery chose for it; once that one is uninstalled, the first installed instead. */
    @Test
    fun aRomStartsInItsChosenEmulatorWhileItIsInstalled() {
        val app = RuntimeEnvironment.getApplication()
        val pm = shadowOf(app.packageManager)
        pm.installPackage(PackageInfo().apply { packageName = "com.retroarch.aarch64" })
        pm.installPackage(PackageInfo().apply { packageName = "com.retroarch" })
        val rom = game(
            GameSource.EMULATION,
            "com.retroarch",
            extras = mapOf(
                Emulation.EXTRA_SYSTEM to "nes",
                Emulation.EXTRA_DOCUMENT_ID to "primary:ROMs/nes/nova.nes",
                Emulation.EXTRA_DOCUMENT_URI to "content://com.android.externalstorage.documents/document/primary%3AROMs%2Fnes%2Fnova.nes",
                Emulation.EXTRA_EMULATOR to "com.retroarch",
            ),
        )

        assertEquals("com.retroarch", LaunchIntents.build(rom, app.packageManager).component?.packageName)

        pm.deletePackage("com.retroarch")
        assertEquals("com.retroarch.aarch64", LaunchIntents.build(rom, app.packageManager).component?.packageName)
    }

    /** A Windows shortcut opens in Winlator as ES-DE opens it: the .desktop file's path in `shortcut_path`, a fresh task. */
    @Test
    fun aWindowsShortcutOpensInWinlatorByItsFilePath() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = "com.winlator.vanilla" })
        val shortcut = game(
            GameSource.EMULATION,
            "com.winlator.vanilla",
            extras = mapOf(
                Emulation.EXTRA_SYSTEM to "windows",
                Emulation.EXTRA_DOCUMENT_ID to "A60D-BCE9:ROMs/windows/MCC Launcher.desktop",
                Emulation.EXTRA_DOCUMENT_URI to "content://com.android.externalstorage.documents/document/A60D-BCE9%3AROMs%2Fwindows%2FMCC%20Launcher.desktop",
                Emulation.EXTRA_EMULATOR to "com.winlator.vanilla",
            ),
        )
        val clear = Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP

        val launch = LaunchIntents.build(shortcut, app.packageManager)

        assertEquals(ComponentName("com.winlator.vanilla", "com.winlator.cmod.XServerDisplayActivity"), launch.component)
        assertEquals("/storage/A60D-BCE9/ROMs/windows/MCC Launcher.desktop", launch.getStringExtra("shortcut_path"))
        assertEquals(clear, launch.flags and clear)
        assertEquals(null, launch.data)
        assertEquals(0, LaunchIntents.resume(shortcut, app.packageManager).flags and clear)
    }

    /** Luigi's Mansion 3 in Peanuts: an XCI without its title ID in its name got Peanuts' "plaintext only" refusal. */
    @Test
    fun aSwitchDumpWithoutItsTitleIdGetsItForPeanutsOrSaysWhatsMissing() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = "dev.nxnative.android.peanuts" })
        val luigi = game(
            GameSource.EMULATION,
            "dev.nxnative.android.peanuts",
            extras = mapOf(
                Emulation.EXTRA_SYSTEM to "switch",
                Emulation.EXTRA_EMULATOR to "dev.nxnative.android.peanuts",
                Emulation.EXTRA_DOCUMENT_ID to "A60D-BCE9:ROMs/switch/Luigi's Mansion 3 (World).xci",
                Emulation.EXTRA_DOCUMENT_URI to "content://com.android.externalstorage.documents/document/A60D-BCE9%3AROMs%2Fswitch%2FLuigi.xci",
            ),
        )
        var asked: String? = null
        fun launcher(title: PeanutsTitle) = AndroidGameLauncher(
            app, RecordingTracker(), CoroutineScope(Dispatchers.Unconfined), romAccess = { RomAccess.READABLE },
            peanutsTitle = { _, path -> asked = path; title },
        ) { 42L }

        assertEquals(LaunchResult.Started, launcher(PeanutsTitle.Found("0100DCA0064A6000")).launch(luigi))
        assertEquals("/storage/A60D-BCE9/ROMs/switch/Luigi's Mansion 3 (World).xci", asked)
        assertEquals("0100DCA0064A6000", shadowOf(app).nextStartedActivity.getStringExtra("title_id"))

        val notAdded = launcher(PeanutsTitle.NotAdded).launch(luigi) as LaunchResult.Failed
        assertEquals(PeanutsFix.ADD_GAME, notAdded.peanuts)
        val noFolder = launcher(PeanutsTitle.NoFolder).launch(luigi) as LaunchResult.Failed
        assertEquals(PeanutsFix.CHOOSE_FOLDER, noFolder.peanuts)
        assertEquals("Peanuts isn't started on nothing", null, shadowOf(app).nextStartedActivity)
    }

    /** Nova the Squirrel opened RetroArch on a black screen; a ROM Lumen can't read now fails with a reason instead. */
    @Test
    fun aRomThatIsGoneOrUnreadableFailsWithAReasonAndStartsNothing() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = "com.retroarch.aarch64" })
        val rom = game(
            GameSource.EMULATION,
            "com.retroarch.aarch64",
            extras = mapOf(
                Emulation.EXTRA_SYSTEM to "nes",
                Emulation.EXTRA_DOCUMENT_ID to "primary:ROMs/nes/nova.nes",
                Emulation.EXTRA_DOCUMENT_URI to "content://com.android.externalstorage.documents/document/primary%3AROMs%2Fnes%2Fnova.nes",
            ),
        )
        for ((access, words) in listOf(RomAccess.MISSING to "isn't there", RomAccess.NO_PERMISSION to "Game sources")) {
            val tracker = RecordingTracker()
            val launcher = AndroidGameLauncher(app, tracker, CoroutineScope(Dispatchers.Unconfined), romAccess = { access }) { 42L }

            val result = launcher.launch(rom)

            assertTrue(result is LaunchResult.Failed)
            assertTrue((result as LaunchResult.Failed).reason, result.reason.contains(words))
            assertEquals(null, shadowOf(app).nextStartedActivity)
            assertTrue(tracker.launches.isEmpty())
        }
        val launcher = AndroidGameLauncher(app, RecordingTracker(), CoroutineScope(Dispatchers.Unconfined), romAccess = { RomAccess.READABLE }) { 42L }
        assertEquals(LaunchResult.Started, launcher.launch(rom))
    }

    private fun game(
        source: GameSource,
        packageName: String,
        component: ComponentName? = null,
        extras: Map<String, String> = emptyMap(),
    ) = GameEntry(
        id = "${source.name}:$packageName",
        title = "Test Game",
        packageName = packageName,
        component = component,
        source = source,
        lastPlayedAtMillis = null,
        totalPlayMillis = 0,
        launchExtras = extras,
    )

    private class RecordingTracker : SessionTracker {
        val launches = mutableListOf<Pair<String, Long>>()
        override suspend fun onGameLaunched(game: GameEntry, atMillis: Long) {
            launches += game.id to atMillis
        }
    }
}
