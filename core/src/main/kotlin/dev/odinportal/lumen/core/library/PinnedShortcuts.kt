package dev.odinportal.lumen.core.library

import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.net.Uri
import android.os.Process
import dev.odinportal.lumen.core.metadata.ArtProcessor
import java.io.File
import java.security.MessageDigest

/**
 * Games that are another app's home screen shortcut (user, 2026-12-07, from a player who keeps recomps and Peanuts
 * Native's Switch ports as shortcuts): the app asks the home app to pin one (Peanuts' "Add to home screen") and Lumen,
 * as the home app, keeps it as a game; it starts through [LauncherApps.startShortcut]. Android shows a home app the
 * shortcuts pinned to it again on every scan, so they stay while the app keeps them. Moonlight's are its own source.
 */
object PinnedShortcuts {
    /** The launch extra that makes a library game a shortcut: the shortcut's id in its app ([DiscoveredGame.packageName]). */
    const val EXTRA_SHORTCUT_ID = "lumen.shortcutId"

    fun shortcutId(extras: Map<String, String>): String? = extras[EXTRA_SHORTCUT_ID]?.takeIf { it.isNotBlank() }

    /** The library entry for the shortcut [id] of [packageName], named [label], its icon at [iconUri]. */
    fun entry(packageName: String, id: String, label: String, iconUri: String?): DiscoveredGame = DiscoveredGame(
        id = GameIds.shortcut(packageName, id),
        title = label.ifBlank { packageName },
        packageName = packageName,
        componentClass = null,
        source = GameSource.ANDROID_NATIVE,
        artwork = GameArtwork(iconUri = iconUri),
        launchExtras = mapOf(EXTRA_SHORTCUT_ID to id),
    )

    /** Whether a shortcut of [packageName] is a game here: not Moonlight's (its own source) and not Lumen's own. */
    fun accepts(packageName: String, ownPackage: String): Boolean =
        packageName.isNotBlank() && !Integrations.isMoonlightClient(packageName) &&
            packageName != ownPackage && !packageName.startsWith(Integrations.LUMEN_PACKAGE_PREFIX)

    /** Every shortcut pinned to Lumen as a game; none while Lumen isn't the home app (Android shows them only to it). */
    fun discover(context: Context): List<DiscoveredGame> {
        val launcherApps = context.getSystemService(LauncherApps::class.java) ?: return emptyList()
        val shortcuts = try {
            if (!launcherApps.hasShortcutHostPermission()) return emptyList()
            val query = LauncherApps.ShortcutQuery().setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
            launcherApps.getShortcuts(query, Process.myUserHandle()).orEmpty()
        } catch (_: SecurityException) {
            return emptyList()
        } catch (_: IllegalStateException) {
            return emptyList()
        }
        return shortcuts
            .filter { accepts(it.`package`, context.packageName) && it.isEnabled }
            .map { entry(it.`package`, it.id, label(it), saveIcon(context, launcherApps, it)) }
    }

    /** The shortcut's name: its long label when it has one (the full title), else the short one. */
    fun label(shortcut: ShortcutInfo): String = (shortcut.longLabel ?: shortcut.shortLabel)?.toString()?.trim().orEmpty()

    /** The shortcut's icon as a PNG in Lumen's files (its art until the game's own is found); null when it has none. */
    fun saveIcon(context: Context, launcherApps: LauncherApps, shortcut: ShortcutInfo): String? {
        val file = File(File(context.filesDir, ICON_DIR), hash("${shortcut.`package`}/${shortcut.id}") + ".png")
        val drawable = try {
            launcherApps.getShortcutIconDrawable(shortcut, context.resources.displayMetrics.densityDpi)
        } catch (_: RuntimeException) {
            null
        } ?: return file.takeIf { it.isFile }?.let { Uri.fromFile(it).toString() }
        return try {
            file.parentFile?.mkdirs()
            val bitmap = ArtProcessor.renderIcon(drawable, ICON_SIZE)
            file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            Uri.fromFile(file).toString()
        } catch (_: java.io.IOException) {
            null
        }
    }

    /** Starts the shortcut; false when the app or the shortcut is gone, or Android refuses it. */
    fun start(context: Context, packageName: String, id: String, options: android.os.Bundle?): Boolean {
        val launcherApps = context.getSystemService(LauncherApps::class.java) ?: return false
        return try {
            launcherApps.startShortcut(packageName, id, null, options, Process.myUserHandle())
            true
        } catch (_: android.content.ActivityNotFoundException) {
            false
        } catch (_: IllegalStateException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun hash(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(12).joinToString("") { "%02x".format(it) }

    private const val ICON_DIR = "shortcut-icons"
    private const val ICON_SIZE = 512
}
