package dev.odinportal.lumen.home.launch

import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import dev.odinportal.lumen.core.library.Integrations
import dev.odinportal.lumen.core.metadata.TitleMatcher

/** One node of GameNative's window as Lumen's accessibility service sees it (a fake in tests). */
interface GnNode {
    val text: CharSequence?
    val description: CharSequence?
    val isVisible: Boolean
    val isClickable: Boolean
    val isSelected: Boolean
    val isScrollable: Boolean

    /** Where it is drawn: its top and left edge on screen. */
    val top: Int
    val left: Int

    val children: List<GnNode>
    fun click(): Boolean
    fun scrollForward(): Boolean
    fun scrollBackward(): Boolean

    /** A text field (GameNative's library search). */
    val isEditable: Boolean get() = false
    fun setText(text: String): Boolean = false

    /** The keyboard's action key on a text field (GameNative's search hides the keyboard on it). */
    fun imeEnter(): Boolean = false
}

class AccessibilityGnNode(private val node: AccessibilityNodeInfo) : GnNode {
    override val text: CharSequence? get() = node.text
    override val description: CharSequence? get() = node.contentDescription
    override val isVisible: Boolean get() = node.isVisibleToUser
    override val isClickable: Boolean get() = node.isClickable
    override val isSelected: Boolean get() = node.isSelected
    override val isScrollable: Boolean get() = node.isScrollable
    private val bounds: android.graphics.Rect by lazy { android.graphics.Rect().also(node::getBoundsInScreen) }
    override val top: Int get() = bounds.top
    override val left: Int get() = bounds.left
    override val children: List<GnNode> get() = (0 until node.childCount).mapNotNull { node.getChild(it)?.let(::AccessibilityGnNode) }
    override fun click(): Boolean = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    override fun scrollForward(): Boolean = node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
    override fun scrollBackward(): Boolean = node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
    override val isEditable: Boolean get() = node.isEditable
    override fun setText(text: String): Boolean = node.performAction(
        AccessibilityNodeInfo.ACTION_SET_TEXT,
        android.os.Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) },
    )
    override fun imeEnter(): Boolean =
        android.os.Build.VERSION.SDK_INT >= 30 && node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
}

/**
 * GameNative's own words (its `strings.xml`, v1.4.x) for what Lumen recognises on its screens. The English ones are always
 * known; [read] adds the ones GameNative's resources give in the device's language. Formats use GameNative's `%1$s`.
 */
class GameNativeLabels(
    play: Set<String> = setOf(EN_PLAY),
    install: Set<String> = setOf(EN_INSTALL),
    installedMark: Set<String> = setOf(EN_INSTALLED_MARK),
    back: Set<String> = setOf(EN_BACK),
    uninstalledFormats: Set<String> = setOf(EN_UNINSTALLED),
    notInstalledFormats: Set<String> = setOf(EN_NOT_INSTALLED),
    search: Set<String> = setOf(EN_SEARCH),
) {
    val play = play.normalised()
    val install = install.normalised()
    val installedMark = installedMark.normalised()
    val back = back.normalised()
    val search = search.normalised()
    val uninstalled = uninstalledFormats.mapNotNull(::formatRegex)
    val notInstalled = notInstalledFormats.mapNotNull(::formatRegex)

    companion object {
        const val EN_PLAY = "Play" // run_app
        const val EN_INSTALL = "Install" // install_app
        const val EN_INSTALLED_MARK = "Installed" // library_installed: the check on an installed game's card
        const val EN_BACK = "Back" // back
        const val EN_SEARCH = "Search" // search: the library's search button
        const val EN_UNINSTALLED = "%1\$s has been uninstalled" // library_uninstall_success
        const val EN_NOT_INSTALLED = "%s is not installed. Please install the game first before launching." // game_not_installed_message

        private fun Set<String>.normalised(): Set<String> = mapNotNull { label(it) }.toSet()

        internal fun label(text: CharSequence?): String? = text?.toString()?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        /** "%1$s has been uninstalled" as `^(.+?) has been uninstalled$`; null when the format has no single placeholder. */
        internal fun formatRegex(format: String): Regex? {
            val parts = format.trim().split(PLACEHOLDER)
            if (parts.size != 2) return null
            return Regex("^" + Regex.escape(parts[0]) + "(.+?)" + Regex.escape(parts[1]) + "$", RegexOption.IGNORE_CASE)
        }

        private val PLACEHOLDER = Regex("%(?:1\\$)?s")

        /** English plus GameNative's own words in the device's language, read from its resources (nothing private). */
        fun read(context: Context): GameNativeLabels {
            val res = runCatching { context.createPackageContext(Integrations.GAMENATIVE_PACKAGE, 0).resources }.getOrNull()
                ?: return GameNativeLabels()
            fun local(name: String): Set<String> = runCatching {
                val id = res.getIdentifier(name, "string", Integrations.GAMENATIVE_PACKAGE)
                if (id == 0) emptySet() else setOf(res.getString(id))
            }.getOrDefault(emptySet())
            return GameNativeLabels(
                play = setOf(EN_PLAY) + local("run_app"),
                install = setOf(EN_INSTALL) + local("install_app"),
                installedMark = setOf(EN_INSTALLED_MARK) + local("library_installed"),
                back = setOf(EN_BACK) + local("back"),
                uninstalledFormats = setOf(EN_UNINSTALLED) + local("library_uninstall_success"),
                notInstalledFormats = setOf(EN_NOT_INSTALLED) + local("game_not_installed_message"),
                search = setOf(EN_SEARCH) + local("search"),
            )
        }
    }
}

/** An owned GameNative Steam game Lumen can recognise by its title. */
data class GnCandidate(val appId: Int, val title: String)

/** What a look at GameNative's screen said about one game. */
data class GnSighting(val appId: Int, val installed: Boolean, val why: Why) {
    enum class Why { PAGE_PLAY, PAGE_INSTALL, UNINSTALLED, NOT_INSTALLED_DIALOG, LIBRARY_CARD }
}

/** A node of a flattened window, with where it sits (for a tab's siblings). */
class GnFlat(val node: GnNode, val parent: GnFlat?, val index: Int) {
    val text: String? = node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    val description: String? = node.description?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    val isClickable: Boolean = node.isClickable
}

/** A game card of GameNative's library on screen: its title and whether it carries GameNative's "Installed" check. */
data class GnCard(val title: String, val installed: Boolean)

/**
 * Reads GameNative's screens (v1.4.x layout, `LibraryAppScreen`, `LibraryGridCard`/`LibraryListCard`).
 * Only derived facts leave: an owned game's appid and whether it is installed, or the library cards' titles and
 * Installed checks for the scan to match. Nothing read is kept.
 */
object GameNativeScreens {
    const val MAX_NODES = 800
    private const val MAX_TITLE_LENGTH = 160

    /** The window's visible nodes, breadth first, at most [max]. */
    fun flatten(root: GnNode, max: Int = MAX_NODES): List<GnFlat> {
        val out = ArrayList<GnFlat>()
        val queue = ArrayDeque<GnFlat>()
        if (root.isVisible) queue += GnFlat(root, null, 0)
        while (queue.isNotEmpty() && out.size < max) {
            val flat = queue.removeFirst()
            out += flat
            flat.node.children.forEachIndexed { i, child -> if (child.isVisible) queue += GnFlat(child, flat, i) }
        }
        return out
    }

    /**
     * What GameNative's windows (all of them: a page, its snackbar, a dialog over it) say about the owned [candidates]:
     * a game's page with Play (installed) or Install (not), "<title> has been uninstalled", its "<title> is not
     * installed" dialog after a launch, or the library's cards with or without their Installed check.
     */
    fun sightings(windows: List<List<GnFlat>>, labels: GameNativeLabels, candidates: List<GnCandidate>): List<GnSighting> {
        if (candidates.isEmpty()) return emptyList()
        val matcher = candidates.map { TitleMatcher.Candidate(it.appId.toString(), it.title) }
        fun match(name: String): Int? = TitleMatcher.select(name, matcher)?.toIntOrNull()
        val out = LinkedHashMap<Int, GnSighting>()
        for (nodes in windows) {
            val texts = nodes.mapNotNull { it.text }
            for (text in texts) {
                labels.uninstalled.firstNotNullOfOrNull { it.find(text)?.groupValues?.get(1) }?.let(::match)
                    ?.let { out[it] = GnSighting(it, false, GnSighting.Why.UNINSTALLED) }
                labels.notInstalled.firstNotNullOfOrNull { it.find(text)?.groupValues?.get(1) }?.let(::match)
                    ?.let { out[it] = GnSighting(it, false, GnSighting.Why.NOT_INSTALLED_DIALOG) }
            }
            page(nodes, labels, ::match)?.let { out.putIfAbsent(it.appId, it) }
            // the library: each card on screen carries GameNative's Installed check or doesn't
            for (card in libraryCards(nodes, labels)) {
                match(card.title)?.let { out.putIfAbsent(it, GnSighting(it, card.installed, GnSighting.Why.LIBRARY_CARD)) }
            }
        }
        return out.values.toList()
    }

    /**
     * A game's page: GameNative's Back button, Play or Install (its main button and the controller bar both say it; never
     * both words), and exactly one owned title among the texts.
     */
    private fun page(nodes: List<GnFlat>, labels: GameNativeLabels, match: (String) -> Int?): GnSighting? {
        if (nodes.none { GameNativeLabels.label(it.description) in labels.back }) return null
        val words = nodes.mapNotNull { GameNativeLabels.label(it.text) }.toSet()
        val play = words.any { it in labels.play }
        val install = words.any { it in labels.install }
        if (play == install) return null
        val known = labels.play + labels.install + labels.back
        val ids = nodes.asSequence()
            .mapNotNull { it.text }
            .filter { it.length <= MAX_TITLE_LENGTH && GameNativeLabels.label(it) !in known }
            .distinct()
            .mapNotNull(match)
            .toSet()
        val id = ids.singleOrNull() ?: return null
        return GnSighting(id, play, if (play) GnSighting.Why.PAGE_PLAY else GnSighting.Why.PAGE_INSTALL)
    }

    /** Whether the window is a game's page (the scan steps back from one to the library). */
    fun isGamePage(nodes: List<GnFlat>, labels: GameNativeLabels): Boolean {
        if (nodes.none { GameNativeLabels.label(it.description) in labels.back }) return false
        return nodes.any { val w = GameNativeLabels.label(it.text); w in labels.play || w in labels.install }
    }

    /**
     * The game cards of GameNative's library on screen, in reading order (the tree doesn't keep it) (v1.4.x `LibraryGridCard`/`LibraryListCard`): a clickable node
     * straight under a scrolling list, holding the game's title (its first text with a letter) and at least one more
     * text (the card's stats or subtitle; a tab of the tab row has only its label). The card is installed when one of its
     * nodes is described as GameNative's "Installed" check.
     */
    fun libraryCards(nodes: List<GnFlat>, labels: GameNativeLabels): List<GnCard> =
        cardNodes(nodes, labels).map { it.second }

    private fun cardNodes(nodes: List<GnFlat>, labels: GameNativeLabels): List<Pair<GnFlat, GnCard>> {
        val inside = LinkedHashMap<GnFlat, MutableList<GnFlat>>()
        for (flat in nodes) {
            if (flat.isClickable && flat.parent?.node?.isScrollable == true) inside.getOrPut(flat) { ArrayList() }
        }
        if (inside.isEmpty()) return emptyList()
        for (flat in nodes) {
            val card = generateSequence(flat.parent) { it.parent }.take(CARD_DEPTH).firstOrNull { it in inside } ?: continue
            inside.getValue(card) += flat
        }
        return inside.mapNotNull { (card, below) ->
            val texts = below.mapNotNull { it.text }
            val title = texts.firstOrNull { text -> text.length <= MAX_TITLE_LENGTH && text.any { it.isLetter() } } ?: return@mapNotNull null
            if (texts.size < 2) return@mapNotNull null
            val installed = (below + card).any { GameNativeLabels.label(it.description) in labels.installedMark }
            card to GnCard(title, installed)
        }.sortedWith(compareBy({ it.first.node.top }, { it.first.node.left }))
    }

    /** The scrolling list or grid holding the cards: the scrollable parent of the most cards (not the tab row). */
    fun cardContainer(nodes: List<GnFlat>, labels: GameNativeLabels): GnNode? =
        cardNodes(nodes, labels).mapNotNull { it.first.parent }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key?.node

    private const val CARD_DEPTH = 4
}
