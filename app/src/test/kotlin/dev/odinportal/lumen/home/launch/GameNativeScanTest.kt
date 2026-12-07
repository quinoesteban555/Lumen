package dev.odinportal.lumen.home.launch

import dev.odinportal.lumen.home.launch.GameNativeScan.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The read of GameNative's library against a fake GameNative that scrolls when the scan asks. */
class GameNativeScanTest {
    private val labels = GameNativeLabels()

    /** GameNative's library: [games] (title to installed), shown [pageSize] cards at a time from [page]. */
    private class FakeGameNative(val games: List<Pair<String, Boolean>>, val pageSize: Int = 4) {
        var page = 0
        var forward = 0
        var backward = 0
        var pressed = 0

        fun window(): FakeGnNode = GameNativeTrees.library(
            games.drop(page * pageSize).take(pageSize).map { (title, installed) -> GameNativeTrees.card(title, installed) },
            onScroll = {
                forward++
                if ((page + 1) * pageSize < games.size) {
                    page++
                    true
                } else {
                    false
                }
            },
            onScrollBack = {
                backward++
                if (page > 0) {
                    page--
                    true
                } else {
                    false
                }
            },
        )
    }

    private class Run(val scan: GameNativeScan) {
        var at = 0L
        val steps = mutableListOf<Step>()

        fun until(windows: () -> List<GameNativeScan.Window>, front: Boolean = true, max: Int = 1000): Step {
            repeat(max) {
                at += GameNativeScan.LOOK_EVERY_MS
                val step = scan.step(GameNativeScan.Look(front, windows(), at))
                steps += step
                if (step is Step.Done || step is Step.Abort) return step
            }
            error("the scan never finished")
        }
    }

    private fun full(node: GnNode) = GameNativeScan.Window(GameNativeScreens.flatten(node), fullScreen = true)
    private fun dialog(node: GnNode) = GameNativeScan.Window(GameNativeScreens.flatten(node), fullScreen = false)

    @Test
    fun readsTheWholeLibraryByItsChecksAndScrollsBackToTheTop() {
        // sorted by name: installed games anywhere in the list
        val games = (1..30).map { "Game number $it" to (it in setOf(1, 2, 5, 27)) }
        val gn = FakeGameNative(games)
        val result = Run(GameNativeScan(labels, 0)).until({ listOf(full(gn.window())) })

        assertEquals(
            Step.Done(games.filter { it.second }.map { it.first }.toSet(), games.filterNot { it.second }.map { it.first }.toSet()),
            result,
        )
        assertEquals("back at the top, where the player left it", 0, gn.page)
        assertTrue("scrolled to the end", gn.forward >= games.size / gn.pageSize - 1)
    }

    @Test
    fun withInstalledGamesFirstTheReadStopsOnceTheyAreBehind() {
        val games = (1..6).map { "Installed $it" to true } + (1..200).map { "Other $it" to false }
        val gn = FakeGameNative(games)
        val result = Run(GameNativeScan(labels, 0)).until({ listOf(full(gn.window())) }) as Step.Done

        assertEquals((1..6).map { "Installed $it" }.toSet(), result.installed)
        assertTrue("stopped early: ${gn.forward} scrolls", gn.forward < 6)
        assertTrue("only games seen are said not installed", result.notInstalled.size < 30)
        assertEquals(0, gn.page)
    }

    @Test
    fun anotherSortIsReadToTheEnd() {
        // alphabetical: an installed game after not-installed ones
        val games = (1..30).map { "Game $it" to (it == 2 || it == 29) }
        val gn = FakeGameNative(games)
        val result = Run(GameNativeScan(labels, 0)).until({ listOf(full(gn.window())) }) as Step.Done
        assertEquals(setOf("Game 2", "Game 29"), result.installed)
    }

    @Test
    fun aLibraryWithNothingInstalledSaysSo() {
        val gn = FakeGameNative(listOf("Hades" to false, "Celeste" to false))
        val result = Run(GameNativeScan(labels, 0)).until({ listOf(full(gn.window())) })
        assertEquals(Step.Done(emptySet(), setOf("Hades", "Celeste")), result)
    }

    @Test
    fun aDialogWithButtonsStopsTheScanAndNothingInItIsPressed() {
        val gn = FakeGameNative(listOf("Hades" to true))
        var pressed = false
        val saveConflict = FakeGnNode(
            children = listOf(
                FakeGnNode(text = "Save conflict"),
                FakeGnNode(text = "Keep local", isClickable = true, onClick = { pressed = true; true }),
                FakeGnNode(text = "Keep cloud", isClickable = true, onClick = { pressed = true; true }),
            ),
        )
        val result = Run(GameNativeScan(labels, 0)).until({ listOf(dialog(saveConflict), full(gn.window())) })

        assertTrue(result is Step.Abort)
        assertEquals(false, pressed)
        assertEquals(0, gn.forward)
    }

    @Test
    fun aLoadingDialogWithNothingToPressIsWaitedOut() {
        val gn = FakeGameNative(listOf("Hades" to true))
        var looks = 0
        val loading = FakeGnNode(children = listOf(FakeGnNode(text = "Connecting to Steam…")))
        val result = Run(GameNativeScan(labels, 0)).until({
            looks++
            if (looks < 5) listOf(dialog(loading), full(gn.window())) else listOf(full(gn.window()))
        })
        assertEquals(Step.Done(setOf("Hades"), emptySet()), result)
    }

    @Test
    fun aGamesPageIsSteppedBackFrom() {
        val gn = FakeGameNative(listOf("Hades" to true))
        var onPage = true
        val run = Run(GameNativeScan(labels, 0))
        var step: Step
        do {
            run.at += GameNativeScan.LOOK_EVERY_MS
            val window = if (onPage) GameNativeTrees.page("Hades", installed = true) else gn.window()
            step = run.scan.step(GameNativeScan.Look(true, listOf(full(window)), run.at))
            if (step == Step.Back) onPage = false
        } while (step !is Step.Done && step !is Step.Abort)

        assertEquals(Step.Done(setOf("Hades"), emptySet()), step)
    }

    @Test
    fun anUnknownScreenGivesUpAfterTheTimeLimit() {
        // GameNative's sign-in screen: nothing Lumen knows
        val login = FakeGnNode(children = listOf(FakeGnNode(text = "Sign in to Steam"), FakeGnNode(text = "Username", isClickable = true)))
        val run = Run(GameNativeScan(labels, 0))
        val result = run.until({ listOf(full(login)) })
        assertTrue(result is Step.Abort)
        assertTrue(run.at > GameNativeScan.TIMEOUT_MS)
        assertTrue(run.steps.none { it == Step.Back })
    }

    @Test
    fun theLibraryGoingAwayMidReadStopsTheScan() {
        val gn = FakeGameNative((1..10).map { "G$it" to true }, pageSize = 2)
        val login = FakeGnNode(children = listOf(FakeGnNode(text = "Sign in to Steam")))
        var looks = 0
        val result = Run(GameNativeScan(labels, 0)).until({
            looks++
            listOf(full(if (looks < 4) gn.window() else login))
        })
        assertTrue(result is Step.Abort)
    }

    @Test
    fun gameNativeLeavingTheFrontMidReadStopsTheScan() {
        val gn = FakeGameNative((1..10).map { "G$it" to true }, pageSize = 2)
        val run = Run(GameNativeScan(labels, 0))
        repeat(6) {
            run.at += GameNativeScan.LOOK_EVERY_MS
            assertEquals(Step.Wait, run.scan.step(GameNativeScan.Look(true, listOf(full(gn.window())), run.at)))
        }
        val left = run.scan.step(GameNativeScan.Look(false, emptyList(), run.at + GameNativeScan.LOOK_EVERY_MS))
        assertTrue(left is Step.Abort)
    }
}
