package dev.odinportal.lumen.home.launch

import android.content.SharedPreferences
import dev.odinportal.lumen.privileged.PrivilegedGateway
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject

/** The tuning a per-game profile sets; a null field is left as the device has it. */
data class TuningProfile(val performanceMode: Int? = null, val fanMode: Int? = null, val refreshRate: Int? = null) {
    fun toJson(): String = JSONObject().apply {
        performanceMode?.let { put("performanceMode", it) }
        fanMode?.let { put("fanMode", it) }
        refreshRate?.let { put("refreshRate", it) }
    }.toString()

    companion object {
        fun fromJson(json: String?): TuningProfile? = json?.let {
            runCatching {
                val o = JSONObject(it)
                fun int(key: String) = if (o.has(key)) o.getInt(key) else null
                TuningProfile(int("performanceMode"), int("fanMode"), int("refreshRate"))
            }.getOrNull()
        }
    }
}

/**
 * Per-game performance profiles (root): the performance mode, fan mode and refresh rate a game plays with.
 *
 * When a game Lumen started comes to the front, the device's own values are kept as the global ones ("restore") and the
 * game's profile, if it has one, is written. When the game ends, a profile that was in force is undone by writing the kept
 * values back. The kept values are stored, so a crash or a restart of Lumen in the middle still restores them on the next
 * start ([recover]). A game without a profile changes nothing: what the player sets then stays, as the global values.
 * Never writes anything in the background beyond these two moments.
 */
internal class GameProfiles(
    private val prefs: SharedPreferences,
    private val scope: CoroutineScope,
    private val gateway: PrivilegedGateway,
    /**
     * Writes a profile's values. The service writes through the quick panel's root side, whose cached values change at
     * once, so an open panel shows what was just put back.
     */
    private val write: (TuningProfile) -> Unit = { profile ->
        scope.launch {
            profile.performanceMode?.let { gateway.setPerformanceMode(it) }
            profile.fanMode?.let { gateway.setFanMode(it) }
            profile.refreshRate?.let { gateway.setRefreshRate(it) }
        }
    },
) {
    /** The game the kept values belong to, while one is playing. */
    var gameId: String? = null
        private set

    /** The device's values as the running game started (kept only in memory unless a profile is in force). */
    private var startValues: TuningProfile? = null

    fun profile(gameId: String): TuningProfile? = TuningProfile.fromJson(prefs.getString(KEY_PREFIX + gameId, null))

    /** The running game has its own profile. */
    fun active(): Boolean = gameId?.let { profile(it) } != null

    /** A game Lumen started is in front for the first time this session: keep the device's values, apply its profile. */
    fun gameStarted(id: String) {
        if (gameId == id) return
        gameId = id
        startValues = null
        scope.launch {
            // a profile still in force from a game that ended without Lumen seeing it (a crash) is undone first
            restoreKept()
            val now = gateway.deviceTuning() ?: return@launch
            val kept = TuningProfile(now.performanceMode, now.fanMode, now.refreshRate)
            startValues = kept
            val profile = profile(id) ?: return@launch
            prefs.edit().putString(KEY_KEPT, kept.toJson()).apply()
            write(profile)
        }
    }

    /** The game ended: a profile in force is undone. */
    fun gameEnded() {
        gameId = null
        startValues = null
        restoreKept()
    }

    /** Lumen's service started: values kept by a session that never ended cleanly go back, unless a game is playing. */
    fun recover(gamePlaying: Boolean) {
        if (gamePlaying || prefs.getString(KEY_KEPT, null) == null) return
        restoreKept()
    }

    /**
     * "This game only" turned on with the device at [current]: kept as the running game's profile (the device's values
     * from before the game, kept as it started, come back when it ends). Off: the profile goes and the kept values come
     * back now.
     */
    fun setActive(on: Boolean, current: TuningProfile) {
        val id = gameId ?: return
        if (on) {
            // stored at once, so the switch reads back on as soon as it is turned on
            val edit = prefs.edit()
            // the values the game started with come back when it ends
            if (prefs.getString(KEY_KEPT, null) == null) edit.putString(KEY_KEPT, (startValues ?: current).toJson())
            edit.putString(KEY_PREFIX + id, current.toJson()).apply()
        } else {
            prefs.edit().remove(KEY_PREFIX + id).apply()
            restoreKept()
        }
    }

    /** A tuning row changed while the running game's profile is in force: the profile follows. */
    fun tuningChanged(current: TuningProfile) {
        val id = gameId ?: return
        if (profile(id) == null) return
        prefs.edit().putString(KEY_PREFIX + id, current.toJson()).apply()
    }

    private fun restoreKept() {
        val kept = TuningProfile.fromJson(prefs.getString(KEY_KEPT, null)) ?: return
        write(kept)
        prefs.edit().remove(KEY_KEPT).apply()
    }

    companion object {
        const val PREFS = "lumen_game_profiles"
        private const val KEY_PREFIX = "profile:"
        private const val KEY_KEPT = "kept"
    }
}
