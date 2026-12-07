package dev.odinportal.lumen.core.library

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * How Lumen learnt whether GameNative has a Steam game installed, without GameNative telling it (it exposes no install
 * state). [direct] evidence is about one game at one moment: its download finished ([DOWNLOAD]), it launched through Lumen
 * ([LAUNCH]), or GameNative's page for it showed Play or Install ([SCREEN]). A [SCAN] read GameNative's whole Installed
 * list once. Frontend Sync files, when the player set them up, beat all of these (see [GameNativeSource.merge]).
 */
enum class InstallEvidenceSource(val direct: Boolean) { DOWNLOAD(true), LAUNCH(true), SCREEN(true), SCAN(false) }

data class InstallEvidence(val installed: Boolean, val source: InstallEvidenceSource, val seenAt: Long)

/** The last scan of GameNative's library: when one last finished, and the tries since (failed ones included). */
data class GameNativeScanState(val lastScanAt: Long?, val attempts: Int, val lastAttemptAt: Long?)

object InstallEvidenceRules {
    /**
     * A scan doesn't overrule direct evidence this recent: the list it read may predate a download that just finished.
     * Older direct evidence gives way to a newer scan (a game deleted in GameNative leaves no other trace).
     */
    const val DIRECT_BEATS_SCAN_MS = 60 * 60 * 1000L

    /** A seen-again with the same verdict is written only this often (the time decides [DIRECT_BEATS_SCAN_MS]). */
    const val REFRESH_SEEN_MS = 10 * 60 * 1000L

    /** An install Lumen asked GameNative for is looked for in finished downloads this long. */
    const val INSTALL_REQUEST_MS = 24 * 60 * 60 * 1000L

    /** Whether [new] replaces [old]: newer direct evidence always; a scan only over a scan or over stale direct evidence. */
    fun accept(old: InstallEvidence?, new: InstallEvidence): Boolean = when {
        old == null -> true
        new.source.direct -> new.seenAt >= old.seenAt
        !old.source.direct -> new.seenAt >= old.seenAt
        else -> new.seenAt - old.seenAt > DIRECT_BEATS_SCAN_MS
    }
}

/**
 * Lumen's own record of which of the player's owned Steam games GameNative has installed: Steam appid to the last
 * [InstallEvidence], in a small text file in no-backup storage (device state, meaningless on another device). Nothing but
 * appids, verdicts, sources and times is kept; no screen text. Thread-safe; [changes] ticks when a verdict changes.
 */
class GameNativeInstallStore(private val file: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val lock = Any()
    private var loaded = false
    private val evidence = HashMap<Int, InstallEvidence>()
    private val requests = HashMap<Int, Long>()
    private var scan = GameNativeScanState(null, 0, null)
    private val version = MutableStateFlow(0)

    /** Ticks whenever a game's installed verdict changes (the library then refreshes). */
    val changes: StateFlow<Int> = version.asStateFlow()

    fun evidence(): Map<Int, InstallEvidence> = synchronized(lock) {
        load()
        HashMap(evidence)
    }

    fun scanState(): GameNativeScanState = synchronized(lock) {
        load()
        scan
    }

    /** Records one piece of evidence; true when the game's verdict changed. */
    fun record(appId: Int, installed: Boolean, source: InstallEvidenceSource, at: Long = clock()): Boolean = synchronized(lock) {
        load()
        val changed = put(appId, InstallEvidence(installed, source, at))
        if (installed) requests.remove(appId)
        if (changed != null) save()
        if (changed == true) version.value++
        changed == true
    }

    /**
     * A complete read of GameNative's library: every owned game in [installedIds] is installed, every other one in
     * [ownedIds] isn't (each subject to [InstallEvidenceRules.accept]).
     */
    fun recordScan(installedIds: Set<Int>, ownedIds: Set<Int>, at: Long = clock()) = synchronized(lock) {
        load()
        var changed = false
        for (id in ownedIds + installedIds) {
            if (put(id, InstallEvidence(id in installedIds, InstallEvidenceSource.SCAN, at)) == true) changed = true
        }
        scan = scan.copy(lastScanAt = at)
        save()
        if (changed) version.value++
    }

    /** A scan is starting (it may fail): counted so a failing one isn't retried on every return to Lumen. */
    fun scanAttempted(at: Long = clock()) = synchronized(lock) {
        load()
        scan = scan.copy(attempts = scan.attempts + 1, lastAttemptAt = at)
        save()
    }

    /** Lumen sent the player to GameNative to install [appId]: its next finished download is likely this game. */
    fun requestInstall(appId: Int, at: Long = clock()) = synchronized(lock) {
        load()
        requests[appId] = at
        save()
    }

    /** The installs asked for within [InstallEvidenceRules.INSTALL_REQUEST_MS], newest first. */
    fun pendingInstalls(now: Long = clock()): List<Int> = synchronized(lock) {
        load()
        requests.filterValues { now - it in 0..InstallEvidenceRules.INSTALL_REQUEST_MS }
            .entries.sortedByDescending { it.value }.map { it.key }
    }

    /** null: nothing to write; false: only the time moved on; true: the verdict changed (or is new). */
    private fun put(appId: Int, new: InstallEvidence): Boolean? {
        val old = evidence[appId]
        if (!InstallEvidenceRules.accept(old, new)) return null
        if (old != null && old.installed == new.installed) {
            if (old.source == new.source && new.seenAt - old.seenAt < InstallEvidenceRules.REFRESH_SEEN_MS) return null
            evidence[appId] = new
            return false
        }
        evidence[appId] = new
        return true
    }

    private fun load() {
        if (loaded) return
        loaded = true
        val lines = try {
            if (file.exists()) file.readLines() else return
        } catch (_: IOException) {
            return
        }
        if (lines.firstOrNull() != HEADER) return
        for (line in lines.drop(1)) {
            val parts = line.split(' ')
            when (parts.firstOrNull()) {
                // "scan2": the failed attempts of the first scan, which looked for an Installed tab GameNative hasn't got, are forgotten
                "scan2" -> if (parts.size == 4) {
                    scan = GameNativeScanState(parts[1].toLongOrNull(), parts[2].toIntOrNull() ?: 0, parts[3].toLongOrNull())
                }
                "e" -> if (parts.size == 5) {
                    val id = parts[1].toIntOrNull() ?: continue
                    val source = InstallEvidenceSource.entries.firstOrNull { it.name == parts[3] } ?: continue
                    val at = parts[4].toLongOrNull() ?: continue
                    evidence[id] = InstallEvidence(parts[2] == "1", source, at)
                }
                "r" -> if (parts.size == 3) {
                    val id = parts[1].toIntOrNull() ?: continue
                    requests[id] = parts[2].toLongOrNull() ?: continue
                }
            }
        }
    }

    private fun save() {
        val text = buildString {
            appendLine(HEADER)
            appendLine("scan2 ${scan.lastScanAt ?: "-"} ${scan.attempts} ${scan.lastAttemptAt ?: "-"}")
            for ((id, e) in evidence.entries.sortedBy { it.key }) appendLine("e $id ${if (e.installed) 1 else 0} ${e.source.name} ${e.seenAt}")
            for ((id, at) in requests) appendLine("r $id $at")
        }
        try {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(text)
            try {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (_: IOException) {
            // kept in memory; written again with the next change
        }
    }

    private companion object {
        const val HEADER = "lumen-gamenative-installs 1"
    }
}
