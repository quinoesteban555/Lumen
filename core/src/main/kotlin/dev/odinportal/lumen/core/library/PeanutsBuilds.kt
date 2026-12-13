package dev.odinportal.lumen.core.library

import android.content.Context
import dev.odinportal.lumen.core.romm.FileTree
import dev.odinportal.lumen.core.romm.SafFileTree
import java.io.IOException

/** What Lumen knows of the title ID Peanuts needs to start a Switch dump it built. */
sealed interface PeanutsTitle {
    data class Found(val id: String) : PeanutsTitle

    /** Peanuts' folder holds no build of the dump: Peanuts hasn't added the game. */
    data object NotAdded : PeanutsTitle

    /** No title ID known and Lumen can't read Peanuts' folder (never chosen, or access lost). */
    data object NoFolder : PeanutsTitle
}

/**
 * Peanuts' builds of Switch dumps (its direct NSP/XCI import). Peanuts starts one only by its title ID, which a dump's
 * name often lacks (`Game (World).xci`); each build folder's `direct/nsp-direct.tsv` names the dump and its title ID.
 * Build folders are in the Peanuts folder (`<title ID>/`) or a folder in it (`Botw/<title ID>/`), or are the chosen
 * folder itself.
 */
object PeanutsBuilds {
    private val ID = Regex("01[0-9A-F]{14}")
    private const val MAX_FOLDERS = 512

    /** The title ID and the dump's path an `nsp-direct.tsv` holds, or null. */
    fun parse(text: String): Pair<String, String>? {
        val fields = text.lineSequence().mapNotNull { line ->
            val parts = line.split('\t', limit = 2)
            if (parts.size == 2) parts[0].trim() to parts[1].trim() else null
        }.toMap()
        val id = fields["title_id"]?.uppercase()?.takeIf { ID.matches(it) } ?: return null
        val base = fields["base"]?.takeIf { it.startsWith("/") } ?: return null
        return id to base
    }

    /** Every build in [tree] (the Peanuts folder): the dump's path to its title ID. */
    fun index(tree: FileTree): Map<String, String> {
        val found = HashMap<String, String>()
        fun look(children: List<FileTree.Entry>) {
            val direct = children.firstOrNull { it.folder && it.name == "direct" } ?: return
            val tsv = tree.children(direct.id).firstOrNull { !it.folder && it.name == "nsp-direct.tsv" } ?: return
            parse(String(tree.read(tsv.id), Charsets.UTF_8))?.let { (id, path) -> found[path] = id }
        }
        val root = tree.children(tree.rootId)
        look(root) // The player chose one build's folder rather than Peanuts'.
        for (top in root.filter { it.folder }.take(MAX_FOLDERS)) {
            val children = tree.children(top.id)
            look(children)
            for (inner in children.filter { it.folder && ID.matches(it.name.uppercase()) }.take(MAX_FOLDERS)) look(tree.children(inner.id))
        }
        return found
    }

    /**
     * How many games Peanuts built in [tree] (Peanuts' folder): its direct imports and its .nup ports alike, each a folder
     * with a `pack`, `direct` or .nup file (in the folder or a folder in it, as [index] looks).
     */
    fun builds(tree: FileTree): Int {
        fun built(children: List<FileTree.Entry>) = children.any { if (it.folder) it.name == "pack" || it.name == "direct" else it.name.endsWith(".nup", ignoreCase = true) }
        var count = 0
        for (top in tree.children(tree.rootId).filter { it.folder }.take(MAX_FOLDERS)) {
            val children = tree.children(top.id)
            if (built(children)) count++
            count += children.filter { it.folder && ID.matches(it.name.uppercase()) }.take(MAX_FOLDERS).count { built(tree.children(it.id)) }
        }
        return count
    }

    /** [path]'s title ID in [builds]: the same path, else the only build of a file with its name (another mount path). */
    fun titleOf(builds: Map<String, String>, path: String): String? {
        builds[path]?.let { return it }
        val name = path.substringAfterLast('/')
        return builds.filterKeys { it.substringAfterLast('/') == name }.values.distinct().singleOrNull()
    }

    /**
     * The title ID for the dump at [path]: from Peanuts' builds in [tree] (read fresh, so a build added or deleted counts
     * at once), else [learnt] (Eden's, from an earlier play). [tree] null, or failing to read (moved or deleted):
     * Peanuts' folder can't be read.
     */
    fun decide(tree: FileTree?, path: String, learnt: String?): PeanutsTitle {
        val builds = tree?.let {
            try {
                index(it)
            } catch (e: IOException) {
                null
            } catch (e: SecurityException) {
                null
            } catch (e: IllegalArgumentException) {
                null
            }
        }
        val built = builds?.let { titleOf(it, path) }
        return when {
            built != null -> PeanutsTitle.Found(built)
            learnt != null -> PeanutsTitle.Found(learnt)
            builds == null -> PeanutsTitle.NoFolder
            else -> PeanutsTitle.NotAdded
        }
    }

    /** What the folder chosen as Peanuts' ([tree], picked as [folder]) holds; null [tree], or failing to read: access lost. */
    fun folderOf(tree: FileTree?, folder: String): PeanutsFolder {
        tree ?: return PeanutsFolder.AccessLost
        return try {
            if (tree.children(tree.rootId).any { it.folder && it.name == "direct" }) PeanutsFolder.OneGame(folder)
            else PeanutsFolder.Builds(folder, builds(tree))
        } catch (e: IOException) {
            PeanutsFolder.AccessLost
        } catch (e: SecurityException) {
            PeanutsFolder.AccessLost
        } catch (e: IllegalArgumentException) {
            PeanutsFolder.AccessLost
        }
    }
}

/** Peanuts' folder as Game sources shows it. */
sealed interface PeanutsFolder {
    data object NotSet : PeanutsFolder

    /** Moved, deleted, or its access taken back. */
    data object AccessLost : PeanutsFolder

    /** One game's build folder was chosen, not Peanuts': only that game is found. */
    data class OneGame(val folder: String) : PeanutsFolder

    /** Peanuts' folder, with [count] games built in it. */
    data class Builds(val folder: String, val count: Int) : PeanutsFolder
}

/** Peanuts' folder, chosen once by the player, and the title IDs found through it ([PeanutsBuilds]). */
class PeanutsTitles(private val context: Context, private val learnt: (GameEntry) -> String? = { null }) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun setFolder(treeUri: String) {
        SafFileTree.keep(context, treeUri)
        prefs.edit().putString(FOLDER, treeUri).apply()
    }

    /** The title ID to start [game] (its dump at [path]) in Peanuts. */
    fun of(game: GameEntry, path: String): PeanutsTitle {
        val tree = prefs.getString(FOLDER, null)?.let { SafFileTree.open(context, it) }
        return PeanutsBuilds.decide(tree, path, learnt(game))
    }

    /** The chosen folder and what it holds (read now). */
    fun folder(): PeanutsFolder {
        val folder = prefs.getString(FOLDER, null) ?: return PeanutsFolder.NotSet
        return PeanutsBuilds.folderOf(SafFileTree.open(context, folder), folder)
    }

    private companion object {
        const val PREFS = "peanuts"
        const val FOLDER = "folder"
    }
}
