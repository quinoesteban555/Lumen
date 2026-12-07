package dev.odinportal.lumen.home.screenshots

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.TextUnitType
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Bounds checks on a rendered screen, from the semantics tree (every Text has a node with its layout):
 * - [Kind.OFF_SCREEN]: text that runs past the screen's edge outside any scrolling container (a fixed layout wider or
 *   taller than the panel).
 * - [Kind.EDGE]: text flush against the screen's left or right edge (no margin: a layout pushed off the side).
 * - [Kind.CLIPPED]: text a parent cuts off (a box too small for it), outside scrolling containers.
 * - [Kind.SQUEEZED]: text given too little room to read: a box shorter than its line, or cut to an ellipsis after a
 *   few letters ("Ho…").
 * - [Kind.OVERFLOW]: text whose own layout overflows its box without an ellipsis (letters cut mid-glyph).
 * - [Kind.OVERLAP]: two visible texts drawn over each other.
 * It also reports the smallest text on screen in millimetres of letter height on the real panel ([Panel.ppi]).
 * Overlap can't tell layers apart (a dialog over the screen behind), so the reports are read along with the renders.
 */
object LayoutAudit {
    enum class Kind { OFF_SCREEN, EDGE, CLIPPED, SQUEEZED, OVERFLOW, OVERLAP }

    /** [withHint]: an overlap with a hint bar label. */
    data class Issue(val kind: Kind, val text: String, val bounds: Rect, val detail: String = "", val withHint: Boolean = false) {
        override fun toString(): String = "$kind \"${text.take(48)}\" ${bounds.fmt()} $detail".trimEnd()
    }

    /** [whole]: the texts on screen shown whole (on the screen, not clipped, not ended in an ellipsis). */
    data class Report(
        val panel: Panel,
        val issues: List<Issue>,
        val textCount: Int,
        val minFontMm: Float,
        val minFontText: String,
        val whole: Set<String> = emptySet(),
    ) {
        fun of(kind: Kind): List<Issue> = issues.filter { it.kind == kind }

        fun format(): String = buildString {
            appendLine("panel ${panel.label} ${panel.widthPx}x${panel.heightPx} ${"%.2f".format(Locale.ROOT, panel.diagonalInches)}in ${"%.0f".format(Locale.ROOT, panel.ppi)}ppi")
            appendLine("texts $textCount, smallest font ${"%.2f".format(Locale.ROOT, minFontMm)} mm (\"${minFontText.take(40)}\")")
            issues.forEach { appendLine(it.toString()) }
        }
    }

    /** Pixels of tolerance: anti-aliasing and rounding, never a real overflow. */
    private const val SLACK = 2f

    /** A box under this share of its line's height, or an ellipsis after this many letters, can't be read. */
    private const val SQUEEZE = 0.6f
    private const val MIN_WORD = 3

    /** Closer to the side than this is no margin at all. */
    private const val EDGE_PX = 4f

    fun run(compose: SemanticsNodeInteractionsProvider, rootTag: String, panel: Panel): Report {
        val root = compose.onNodeWithTag(rootTag).fetchSemanticsNode().boundsInRoot
        val screen = Rect(0f, 0f, root.width, root.height)
        val texts = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
            .fetchSemanticsNodes(atLeastOneRootRequired = false)
        val issues = mutableListOf<Issue>()
        val visible = mutableListOf<Pair<SemanticsNode, Rect>>()
        val whole = mutableSetOf<String>()
        var minMm = Float.MAX_VALUE
        var minText = ""
        for (node in texts) {
            val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
            if (text.isBlank()) continue
            // (a child a layout chose not to place, such as a figure left out of a full row, isn't drawn)
            if (!node.layoutInfo.isPlaced) continue
            // (a page kept composed but hidden, such as Settings' other page, isn't drawn)
            if (node.isHidden()) continue
            val coords = node.layoutInfo.coordinates
            if (!coords.isAttached) continue
            val pos = coords.positionInRoot() - Offset(root.left, root.top)
            val unclipped = Rect(pos, androidx.compose.ui.geometry.Size(coords.size.width.toFloat(), coords.size.height.toFloat()))
            val clipped = node.boundsInRoot.translate(-root.left, -root.top)
            if (clipped.width <= 0f || clipped.height <= 0f) continue
            val (scrollsAcross, scrollsDown) = node.scrollAxes()
            val layout = node.textLayout()
            if (layout != null) {
                val mm = fontMm(layout, panel)
                if (mm < minMm) {
                    minMm = mm
                    minText = text
                }
                val last = layout.lineCount - 1
                val wide = (0..last).maxOfOrNull { layout.getLineRight(it) - layout.getLineLeft(it) }?.minus(layout.size.width) ?: 0f
                val tall = layout.multiParagraph.height - layout.size.height
                if ((wide > SLACK || tall > SLACK) && last >= 0 && !layout.isLineEllipsized(last)) {
                    issues += Issue(Kind.OVERFLOW, text, unclipped, "box ${layout.size} over by ${wide.toInt()} x ${tall.toInt()} px")
                }
                val lineHeight = if (layout.lineCount > 0) layout.multiParagraph.getLineBottom(0) - layout.multiParagraph.getLineTop(0) else 0f
                val shownChars = if (last >= 0 && layout.isLineEllipsized(0)) layout.getLineEnd(0, visibleEnd = true) else text.length
                if (layout.size.height < SQUEEZE * lineHeight || (text.length > MIN_WORD && shownChars <= MIN_WORD)) {
                    issues += Issue(Kind.SQUEEZED, text, unclipped, "box ${layout.size}, ${shownChars} letters shown")
                }
            }
            val outsideAcross = unclipped.left < screen.left - SLACK || unclipped.right > screen.right + SLACK
            val outsideDown = unclipped.top < screen.top - SLACK || unclipped.bottom > screen.bottom + SLACK
            val outside = (outsideAcross && !scrollsAcross) || (outsideDown && !scrollsDown)
            val shown = clipped.intersect(screen)
            if (outside && shown.width > 0f && shown.height > 0f) {
                issues += Issue(Kind.OFF_SCREEN, text, unclipped)
            } else if (!outsideAcross && !scrollsAcross && (unclipped.left < EDGE_PX || unclipped.right > screen.right - EDGE_PX)) {
                issues += Issue(Kind.EDGE, text, unclipped)
            } else if (!outside && ((!scrollsAcross && clipped.width < unclipped.width - SLACK) || (!scrollsDown && clipped.height < unclipped.height - SLACK))) {
                issues += Issue(Kind.CLIPPED, text, unclipped, "shown ${clipped.fmt()}")
            }
            visible += node to clipped.intersect(screen)
            val ellipsized = layout != null && layout.lineCount > 0 && layout.isLineEllipsized(layout.lineCount - 1)
            val cut = clipped.width < unclipped.width - SLACK || clipped.height < unclipped.height - SLACK
            if (!ellipsized && !cut && screen.contains(unclipped.topLeft) && screen.contains(unclipped.bottomRight - Offset(1f, 1f))) whole += text
        }
        for (i in visible.indices) {
            for (j in i + 1 until visible.size) {
                val (a, ra) = visible[i]
                val (b, rb) = visible[j]
                if (ra.isEmpty || rb.isEmpty) continue
                val overlap = ra.intersect(rb)
                if (overlap.width <= SLACK || overlap.height <= max(SLACK, 0.3f * min(ra.height, rb.height))) continue
                if (a.isAncestorOf(b) || b.isAncestorOf(a)) continue
                // a list scrolling under fixed chrome (the hint bar) behind its fade is by design
                if ((a.scrollAxes() != (false to false)) != (b.scrollAxes() != (false to false))) continue
                val ta = a.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
                val tb = b.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
                // the same words drawn twice in one place: a shadow or outline copy
                if (ta == tb && overlap.width >= 0.9f * min(ra.width, rb.width)) continue
                issues += Issue(Kind.OVERLAP, ta, ra, "with \"${tb.take(40)}\" ${rb.fmt()}", withHint = a.inHint() || b.inHint())
            }
        }
        return Report(panel, issues, visible.size, if (minMm == Float.MAX_VALUE) 0f else minMm, minText, whole)
    }

    /** The font size as letter height on the real panel: px over its pixel density. */
    fun fontMm(layout: TextLayoutResult, panel: Panel): Float {
        val style = layout.layoutInput.style
        val d = layout.layoutInput.density
        val px = when (style.fontSize.type) {
            TextUnitType.Sp -> style.fontSize.value * d.density * d.fontScale
            TextUnitType.Em -> style.fontSize.value * 14f * d.density
            else -> return Float.MAX_VALUE
        }
        return px / panel.ppi * 25.4f
    }

    private fun SemanticsNode.textLayout(): TextLayoutResult? {
        val results = mutableListOf<TextLayoutResult>()
        val action = config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: return null
        return if (action(results)) results.firstOrNull() else null
    }

    /** Whether a container around this node scrolls across, and whether one scrolls down. */
    private fun SemanticsNode.scrollAxes(): Pair<Boolean, Boolean> {
        var across = false
        var down = false
        var node: SemanticsNode? = this
        while (node != null) {
            val c = node.config
            if (c.getOrNull(SemanticsProperties.HorizontalScrollAxisRange) != null) across = true
            if (c.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null) down = true
            node = node.parent
        }
        return across to down
    }

    /** A hint bar label (its hint's tag on it or above it). */
    private fun SemanticsNode.inHint(): Boolean {
        var node: SemanticsNode? = this
        while (node != null) {
            if (node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("hint:") == true) return true
            node = node.parent
        }
        return false
    }

    private fun SemanticsNode.isHidden(): Boolean {
        var node: SemanticsNode? = this
        while (node != null) {
            if (SemanticsProperties.HideFromAccessibility in node.config) return true
            node = node.parent
        }
        return false
    }

    private fun SemanticsNode.isAncestorOf(other: SemanticsNode): Boolean {
        var node = other.parent
        while (node != null) {
            if (node.id == id) return true
            node = node.parent
        }
        return false
    }

    private fun Rect.fmt(): String = "[${left.toInt()},${top.toInt()} ${right.toInt()},${bottom.toInt()}]"
}
