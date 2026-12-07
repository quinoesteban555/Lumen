package dev.odinportal.lumen.home.launch

import android.content.Context
import dev.odinportal.lumen.core.library.GameEntry
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.library.GameNativeInstallStore
import dev.odinportal.lumen.core.library.InstallEvidenceSource
import dev.odinportal.lumen.core.library.InstallState
import dev.odinportal.lumen.core.library.Integrations
import dev.odinportal.lumen.core.metadata.TitleMatcher
import dev.odinportal.lumen.home.shell.GameNativeDetection
import dev.odinportal.lumen.home.shell.gameNativeSteamAppId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Collects the signals that say which owned GameNative Steam games are installed into [store]: finished downloads (from
 * GameNative's notification), launches through Lumen, GameNative's pages read on screen, and the one-time scan of its
 * library. [games] are the library's games (visible and hidden), for the owned titles to match.
 */
class GameNativeDetector(
    private val context: Context,
    private val store: GameNativeInstallStore,
    private val games: () -> List<GameEntry>,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val gameNativeInstalled: () -> Boolean = { Integrations.isInstalled(context.packageManager, Integrations.GAMENATIVE_PACKAGE) },
    private val serviceRunning: () -> Boolean = GameScreenService::isConnected,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** The games the player's Steam Family shares with them: GameNative lists them too, and may have one installed. */
    private val familyGames: () -> List<GnCandidate> = { emptyList() },
) : GameNativeDetection {
    /** GameNative's words, read once per run of Lumen. */
    val labels: GameNativeLabels by lazy { GameNativeLabels.read(context) }

    /** The owned GameNative Steam games, by title. */
    fun candidates(): List<GnCandidate> =
        (games().mapNotNull { game -> gameNativeSteamAppId(game)?.let { GnCandidate(it, game.title) } } + familyGames()).distinctBy { it.appId }

    private fun match(title: String, candidates: List<GnCandidate> = candidates()): Int? =
        TitleMatcher.select(title, candidates.map { TitleMatcher.Candidate(it.appId.toString(), it.title) })?.toIntOrNull()

    /**
     * GameNative's notification says [title]'s download finished: that owned game, or (GameNative names no game, or a name
     * Lumen can't place) the one install Lumen asked for lately.
     */
    fun downloadFinished(title: String) {
        scope.launch(io) {
            val id = match(title) ?: store.pendingInstalls(clock()).singleOrNull() ?: return@launch
            store.record(id, true, InstallEvidenceSource.DOWNLOAD, clock())
        }
    }

    fun sighted(seen: List<GnSighting>) {
        scope.launch(io) {
            val now = clock()
            for (s in seen) store.record(s.appId, s.installed, InstallEvidenceSource.SCREEN, now)
        }
    }

    override fun launched(game: GameEntry) {
        val id = gameNativeSteamAppId(game) ?: return
        scope.launch(io) { store.record(id, true, InstallEvidenceSource.LAUNCH, clock()) }
    }

    override fun searchesFor(game: GameEntry): Boolean = game.source == GameSource.GAMENATIVE && GameScreenService.service() != null

    override fun installRequested(game: GameEntry) {
        if (game.source == GameSource.GAMENATIVE) GameScreenService.service()?.gameNativeEyes?.search(game.title)
        val id = gameNativeSteamAppId(game) ?: return
        scope.launch(io) { store.requestInstall(id, clock()) }
    }

    override fun canScan(): Boolean = gameNativeInstalled() && serviceRunning()

    override fun autoScanDue(): Boolean {
        val state = store.scanState()
        // read again once a week: games installed or removed in GameNative itself since show right without Frontend Sync
        // (a player on Reddit, 2026-12-07: "does not seem to detect if the game is installed or not")
        state.lastScanAt?.let { last -> return clock() - last >= RESCAN_MS && canScan() }
        if (state.attempts >= MAX_AUTO_ATTEMPTS) return false
        val lastAttempt = state.lastAttemptAt
        if (lastAttempt != null && clock() - lastAttempt < AUTO_RETRY_MS) return false
        val unknown = games().any { gameNativeSteamAppId(it) != null && it.installState == InstallState.UNKNOWN }
        return unknown && canScan()
    }

    override fun scan(onDone: (Int?) -> Unit): Boolean {
        val eyes = GameScreenService.service()?.gameNativeEyes ?: return false
        val candidates = candidates()
        val started = eyes.scan(labels) { step ->
            val done = step as? GameNativeScan.Step.Done
            if (done == null) {
                onDone(null)
                return@scan
            }
            scope.launch {
                val installed = withContext(io) {
                    val ids = done.installed.mapNotNull { match(it, candidates) }.toSet()
                    // only the games the library showed: one it didn't (a filtered tab) stays as it was
                    val checked = ids + done.notInstalled.mapNotNull { match(it, candidates) }
                    android.util.Log.i("LumenGameNative", "scan matched ${ids.size} installed, ${checked.size} owned games seen of ${candidates.size}")
                    store.recordScan(ids, checked, clock())
                    ids
                }
                withContext(Dispatchers.Main) { onDone(installed.size) }
            }
        }
        if (started) scope.launch(io) { store.scanAttempted(clock()) }
        return started
    }

    private companion object {
        /** A finished read is done again after this long ([autoScanDue]). */
        private const val RESCAN_MS = 7L * 24 * 60 * 60 * 1000
        const val MAX_AUTO_ATTEMPTS = 3
        const val AUTO_RETRY_MS = 6 * 60 * 60 * 1000L
    }
}
