package dev.odinportal.lumen.home.shell

import dev.odinportal.lumen.core.diagnostics.LumenLog
import android.content.Context
import dev.odinportal.lumen.home.screens.steamAppIdOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID

/**
 * One of the player's own collections ("Couch co-op", "Finish next"): a name and the games in it, in the order they were
 * added. Ids of games no longer in the library stay (the game may come back) and are simply not shown.
 */
data class GameCollection(
    val id: String,
    val name: String,
    val gameIds: List<String> = emptyList(),
    /** A platform's icon, a [dev.odinportal.lumen.home.ui.SystemShape] name the player picked; null: guessed from its name. */
    val icon: String? = null,
) {
    /** Whether [gameId] is in it; any copy of a Steam game (GameNative's or DroidDeck's) counts as the game. */
    fun holds(gameId: String): Boolean = gameIds.any { sameGame(it, gameId) }

    companion object {
        /** The longest name a collection takes. */
        const val MAX_NAME = 24

        fun sameGame(a: String, b: String): Boolean {
            if (a == b) return true
            val steam = steamAppIdOf(a) ?: return false
            return steam == steamAppIdOf(b)
        }

        fun toJson(collections: List<GameCollection>): JSONArray = JSONArray(collections.map { c ->
            JSONObject().put("id", c.id).put("name", c.name).put("games", JSONArray(c.gameIds)).apply { c.icon?.let { put("icon", it) } }
        })

        /** Reads [toJson]'s array, skipping entries without an id or a name. */
        fun fromJson(array: JSONArray?): List<GameCollection> {
            if (array == null) return emptyList()
            return (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id").ifEmpty { return@mapNotNull null }
                val name = o.optString("name").trim().ifEmpty { return@mapNotNull null }
                val games = o.optJSONArray("games")
                val ids = if (games == null) emptyList() else (0 until games.length()).map { games.optString(it) }.filter { it.isNotEmpty() }.distinct()
                GameCollection(id, name.take(MAX_NAME), ids, o.optString("icon").takeIf { it.isNotBlank() })
            }.distinctBy { it.id }
        }
    }
}

/** Where the signed-in player's collections are kept (each profile keeps its own; see [Profile.collections]). */
interface CollectionStore {
    fun read(): List<GameCollection>
    fun write(collections: List<GameCollection>)
}

class MemoryCollectionStore(initial: List<GameCollection> = emptyList()) : CollectionStore {
    private var collections = initial
    override fun read(): List<GameCollection> = collections
    override fun write(collections: List<GameCollection>) {
        this.collections = collections
    }
}

class SharedPrefsCollectionStore(context: Context, name: String = "lumen_collections") : CollectionStore {
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    override fun read(): List<GameCollection> = prefs.getString(KEY, null)?.let {
        try {
            GameCollection.fromJson(JSONArray(it))
        } catch (e: JSONException) {
            LumenLog.w("LumenCollections", "Collections unreadable, starting fresh", e.message)
            emptyList()
        }
    } ?: emptyList()

    override fun write(collections: List<GameCollection>) {
        prefs.edit().putString(KEY, GameCollection.toJson(collections).toString()).apply()
    }

    companion object {
        private const val KEY = "collections"
    }
}

/** Collections as Settings and a game's options list them: by name, case aside (QA 2026-12-05: the two orders differed). */
fun List<GameCollection>.byName(): List<GameCollection> = sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, GameCollection::name))

/** The signed-in player's collections: made, renamed and removed in Settings, filled from a game's options. */
class GameCollections(private val store: CollectionStore, private val newId: () -> String = { UUID.randomUUID().toString() }) {
    private val state = MutableStateFlow(store.read())
    val all: StateFlow<List<GameCollection>> = state

    fun get(id: String): GameCollection? = state.value.firstOrNull { it.id == id }

    /**
     * A new collection called [name] (trimmed, at most [GameCollection.MAX_NAME] characters), holding [firstGame] if given.
     * A name already used gives that collection back (with [firstGame] added). Null for a blank name.
     */
    fun create(name: String, firstGame: String? = null): GameCollection? {
        val clean = cleanName(name) ?: return null
        val existing = state.value.firstOrNull { it.name.equals(clean, ignoreCase = true) }
        if (existing != null) {
            if (firstGame != null) setMember(existing.id, firstGame, true)
            return get(existing.id)
        }
        val made = GameCollection(newId(), clean, listOfNotNull(firstGame))
        save(state.value + made)
        return made
    }

    /** A blank name keeps the old one. */
    fun rename(id: String, name: String) {
        val clean = cleanName(name) ?: return
        save(state.value.map { if (it.id == id) it.copy(name = clean) else it })
    }

    fun delete(id: String) = save(state.value.filterNot { it.id == id })

    /** A platform's icon ([GameCollection.icon]); null goes back to the one its name suggests. */
    fun setIcon(id: String, icon: String?) = save(state.value.map { if (it.id == id) it.copy(icon = icon) else it })

    /** Puts [gameId] in collection [id] (at the end) or takes every copy of it out. */
    fun setMember(id: String, gameId: String, member: Boolean) {
        save(state.value.map { c ->
            when {
                c.id != id -> c
                member -> if (c.holds(gameId)) c else c.copy(gameIds = c.gameIds + gameId)
                else -> c.copy(gameIds = c.gameIds.filterNot { GameCollection.sameGame(it, gameId) })
            }
        })
    }

    fun toggle(id: String, gameId: String) {
        val collection = get(id) ?: return
        setMember(id, gameId, !collection.holds(gameId))
    }

    /** Another player's collections signed in, or a restored backup's. */
    fun replaceAll(collections: List<GameCollection>) = save(collections)

    private fun save(next: List<GameCollection>) {
        if (next == state.value) return
        state.value = next
        store.write(next)
    }

    private fun cleanName(name: String): String? = name.trim().replace(Regex("\\s+"), " ").take(GameCollection.MAX_NAME).trim().ifEmpty { null }
}
