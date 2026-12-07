package dev.odinportal.lumen.home.launch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A node of a fake GameNative window. */
class FakeGnNode(
    override val text: CharSequence? = null,
    override val description: CharSequence? = null,
    override val isClickable: Boolean = false,
    override val isSelected: Boolean = false,
    override val isScrollable: Boolean = false,
    override val top: Int = 0,
    override val left: Int = 0,
    override val children: List<GnNode> = emptyList(),
    override val isVisible: Boolean = true,
    private val onClick: () -> Boolean = { isClickable },
    private val onScroll: () -> Boolean = { false },
    private val onScrollBack: () -> Boolean = { false },
) : GnNode {
    override fun click(): Boolean = onClick()
    override fun scrollForward(): Boolean = onScroll()
    override fun scrollBackward(): Boolean = onScrollBack()
}

/**
 * The windows of GameNative v1.4.1 as its accessibility tree shows them (read from an Odin 3, 2026-12-06):
 * `LibraryAppScreen` (a game's page), the tab row (clickable pills in a scrolling row: "All (335)", Favorites, "Steam (335)",
 * GOG...), and `LibraryGridCard` (a clickable card straight under the scrolling grid: two image views, the title, the
 * "Installed" check when installed, "Family Shared", four stat texts, "Plays well" and "Steam"). GameNative has no
 * Installed tab. If GameNative is redesigned, these are what to update.
 */
object GameNativeTrees {
    /** A game's page: Back, the title, developer and year, Play or Install, Options, Uninstall, and the controller bar. */
    fun page(title: String, installed: Boolean, primary: String = if (installed) "Play" else "Install"): FakeGnNode =
        FakeGnNode(
            children = listOf(
                FakeGnNode(description = "Back", isClickable = true),
                FakeGnNode(
                    children = listOfNotNull(
                        FakeGnNode(text = title),
                        FakeGnNode(text = "Supergiant Games · 2020"),
                        FakeGnNode(
                            children = listOfNotNull(
                                FakeGnNode(text = primary, isClickable = true),
                                FakeGnNode(description = "Options", isClickable = true),
                                if (installed) FakeGnNode(description = "Uninstall", isClickable = true) else null,
                            ),
                        ),
                        FakeGnNode(text = "Playtime"),
                    ),
                ),
                FakeGnNode(
                    children = listOf(
                        FakeGnNode(text = primary),
                        FakeGnNode(text = "Options"),
                        FakeGnNode(text = "Back"),
                    ),
                ),
            ),
        )

    fun card(title: String, installed: Boolean, shared: Boolean = false, installedWord: String = "Installed") = FakeGnNode(
        isClickable = true,
        children = listOfNotNull(
            FakeGnNode(),
            FakeGnNode(),
            FakeGnNode(text = title),
            if (installed) FakeGnNode(description = installedWord) else null,
            if (shared) FakeGnNode(description = "Family Shared") else null,
            FakeGnNode(text = "929"),
            FakeGnNode(text = "30/0"),
            FakeGnNode(text = "?"),
            FakeGnNode(text = "26m"),
            FakeGnNode(description = "Plays well"),
            FakeGnNode(description = "Steam"),
        ),
    )

    /** The library: its toolbar and tab row, the grid of [cards], and the controller bar. */
    fun library(
        cards: List<FakeGnNode>,
        tabs: List<String> = listOf("All (335)", "(16)", "Steam (335)", "GOG", "Epic", "Amazon", "Custom"),
        onScroll: () -> Boolean = { false },
        onScrollBack: () -> Boolean = { false },
    ): FakeGnNode = FakeGnNode(
        children = listOf(
            FakeGnNode(description = "Options", isClickable = true),
            FakeGnNode(
                isScrollable = true,
                children = tabs.map { label -> FakeGnNode(isClickable = true, children = listOf(FakeGnNode(text = label))) },
            ),
            FakeGnNode(description = "Search", isClickable = true),
            FakeGnNode(description = "Add Game", isClickable = true),
            FakeGnNode(isScrollable = true, children = cards.mapIndexed { i, card -> card.at(i) }, onScroll = onScroll, onScrollBack = onScrollBack),
            FakeGnNode(
                children = listOf(
                    FakeGnNode(description = "Select", isClickable = true, children = listOf(FakeGnNode(text = "Select"))),
                    FakeGnNode(description = "Options", isClickable = true, children = listOf(FakeGnNode(text = "Options"))),
                ),
            ),
        ),
    )

    /** The card drawn [index]th in a grid five wide. */
    private fun FakeGnNode.at(index: Int) = FakeGnNode(
        isClickable = isClickable,
        children = children,
        top = (index / 5) * 540,
        left = (index % 5) * 372,
    )

    fun snackbarOver(page: FakeGnNode, message: String) = FakeGnNode(children = listOf(page, FakeGnNode(text = message)))

    fun notInstalledDialog(title: String) = FakeGnNode(
        children = listOf(
            FakeGnNode(text = "Game Not Installed"),
            FakeGnNode(text = "$title is not installed. Please install the game first before launching."),
            FakeGnNode(text = "OK", isClickable = true),
        ),
    )
}

class GameNativeScreensTest {
    private val labels = GameNativeLabels()
    private val owned = listOf(GnCandidate(1145360, "Hades"), GnCandidate(620, "Portal 2"), GnCandidate(504230, "Celeste"))

    private fun flat(node: GnNode) = GameNativeScreens.flatten(node)
    private fun seen(vararg windows: GnNode) = GameNativeScreens.sightings(windows.map(::flat), labels, owned)

    @Test
    fun aGamesPageWithPlayIsInstalledAndWithInstallIsNot() {
        assertEquals(listOf(GnSighting(1145360, true, GnSighting.Why.PAGE_PLAY)), seen(GameNativeTrees.page("Hades", installed = true)))
        assertEquals(listOf(GnSighting(620, false, GnSighting.Why.PAGE_INSTALL)), seen(GameNativeTrees.page("Portal 2", installed = false)))
    }

    @Test
    fun themedTitlesAndButtonsInCapitalsStillMatch() {
        assertEquals(listOf(GnSighting(504230, true, GnSighting.Why.PAGE_PLAY)), seen(GameNativeTrees.page("CELESTE", installed = true, primary = "PLAY")))
    }

    @Test
    fun aPageOfAGameLumenDoesntOwnOrADownloadingOneSaysNothing() {
        assertEquals(emptyList<GnSighting>(), seen(GameNativeTrees.page("Stardew Valley", installed = true)))
        // downloading: Pause instead of Play or Install
        assertEquals(emptyList<GnSighting>(), seen(GameNativeTrees.page("Hades", installed = false, primary = "Pause")))
    }

    @Test
    fun theLibraryIsNoGamesPage() {
        val library = GameNativeTrees.library(listOf(GameNativeTrees.card("Stardew Valley", true), GameNativeTrees.card("Terraria", false)))
        assertFalse(GameNativeScreens.isGamePage(flat(library), labels))
        assertTrue(GameNativeScreens.isGamePage(flat(GameNativeTrees.page("Hades", true)), labels))
    }

    @Test
    fun theUninstalledMessageAndTheNotInstalledDialogSayNotInstalled() {
        val page = GameNativeTrees.page("Hades", installed = false)
        assertEquals(
            listOf(GnSighting(1145360, false, GnSighting.Why.UNINSTALLED)),
            seen(GameNativeTrees.snackbarOver(page, "Hades has been uninstalled")),
        )
        assertEquals(
            listOf(GnSighting(620, false, GnSighting.Why.NOT_INSTALLED_DIALOG)),
            seen(GameNativeTrees.notInstalledDialog("Portal 2")),
        )
    }

    @Test
    fun theLibrarysCardsSayWhichAreInstalledByTheirCheck() {
        val library = GameNativeTrees.library(
            listOf(
                GameNativeTrees.card("Hades", installed = true, shared = true),
                GameNativeTrees.card("Portal 2", installed = false, shared = true),
                GameNativeTrees.card("Stardew Valley", installed = true),
            ),
        )
        val nodes = flat(library)
        assertEquals(
            listOf(GnCard("Hades", true), GnCard("Portal 2", false), GnCard("Stardew Valley", true)),
            GameNativeScreens.libraryCards(nodes, labels),
        )
        val grid = GameNativeScreens.cardContainer(nodes, labels)
        assertEquals("the grid, not the tab row", 3, grid!!.children.size)
        // passively: the owned ones, with or without their check
        assertEquals(
            setOf(GnSighting(1145360, true, GnSighting.Why.LIBRARY_CARD), GnSighting(620, false, GnSighting.Why.LIBRARY_CARD)),
            seen(library).toSet(),
        )
    }

    @Test
    fun theTabRowAndTheControllerBarAreNoCards() {
        val nodes = flat(GameNativeTrees.library(emptyList()))
        assertEquals(emptyList<GnCard>(), GameNativeScreens.libraryCards(nodes, labels))
        assertNull(GameNativeScreens.cardContainer(nodes, labels))
    }

    @Test
    fun gameNativesWordsInAnotherLanguageAreUsedToo() {
        val german = GameNativeLabels(
            play = setOf(GameNativeLabels.EN_PLAY, "Spielen"),
            back = setOf(GameNativeLabels.EN_BACK, "Zurück"),
            installedMark = setOf(GameNativeLabels.EN_INSTALLED_MARK, "Installiert"),
        )
        val page = FakeGnNode(children = listOf(FakeGnNode(description = "Zurück"), FakeGnNode(text = "Hades"), FakeGnNode(text = "Spielen")))
        assertEquals(listOf(GnSighting(1145360, true, GnSighting.Why.PAGE_PLAY)), GameNativeScreens.sightings(listOf(flat(page)), german, owned))
        val library = GameNativeTrees.library(listOf(GameNativeTrees.card("Celeste", installed = true, installedWord = "Installiert")))
        assertEquals(listOf(GnCard("Celeste", true)), GameNativeScreens.libraryCards(flat(library), german))
    }

    @Test
    fun formatsWithoutOnePlaceholderAreDropped() {
        assertNull(GameNativeLabels.formatRegex("No placeholder"))
        val uninstalled = GameNativeLabels.formatRegex("%1\$s has been uninstalled")!!
        assertEquals("Hades", uninstalled.find("Hades has been uninstalled")!!.groupValues[1])
        assertNull(uninstalled.find("Hades was installed"))
    }
}
