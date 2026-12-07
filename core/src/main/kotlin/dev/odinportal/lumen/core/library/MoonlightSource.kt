package dev.odinportal.lumen.core.library

import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.os.Bundle
import android.os.Process
import java.util.UUID

/** Moonlight's pinned shortcuts are readable only while Lumen is the default HOME (shortcut host). */
class MoonlightNotShortcutHostException :
    IllegalStateException("Lumen is not the default home app, so Moonlight's pinned shortcuts cannot be read")

/**
 * Moonlight has no query API: its PosterContentProvider serves box art only. Games are discovered from
 * Moonlight's pinned game shortcuts, readable only while Lumen is the default HOME (shortcut host).
 * Entries the user adds by hand ([AndroidLibraryRepository.addMoonlightApp]) are stored as manual rows
 * and are not produced here.
 */
class MoonlightSource(private val context: Context) : LibrarySource {
    override val source = GameSource.MOONLIGHT
    override val providerPackage: String get() = Integrations.moonlightClient

    data class PinnedApp(
        val hostUuid: String,
        val hostName: String?,
        val appId: String,
        val appName: String,
        val hdr: Boolean = false,
    )

    /** What Lumen can see of a shortcut. [intentExtras] are the string forms of its intents' extras. */
    data class ShortcutFields(
        val packageName: String,
        val id: String,
        val label: String,
        val intentExtras: Map<String, String>,
    )

    override suspend fun discover(): List<DiscoveredGame> {
        Integrations.refreshMoonlightClient(context.packageManager)
        if (!Integrations.isInstalled(context.packageManager, providerPackage)) return emptyList()
        val launcherApps = context.getSystemService(LauncherApps::class.java)
        if (!launcherApps.hasShortcutHostPermission()) throw MoonlightNotShortcutHostException()

        val query = LauncherApps.ShortcutQuery()
            .setPackage(providerPackage)
            .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
        val shortcuts = launcherApps.getShortcuts(query, Process.myUserHandle()).orEmpty()
        return shortcuts
            .mapNotNull { parseShortcut(fieldsOf(it)) }
            .distinctBy { it.hostUuid to it.appId }
            .map(::entry)
    }

    companion object {
        private const val UUID_LENGTH = 36

        fun fieldsOf(shortcut: ShortcutInfo): ShortcutFields {
            val extras = LinkedHashMap<String, String>()
            shortcut.intents.orEmpty().forEach { intent -> intent.extras?.let { extras.putAll(stringValues(it)) } }
            return ShortcutFields(
                packageName = shortcut.`package`,
                id = shortcut.id,
                label = if (Integrations.isMoonlightClient(shortcut.`package`)) shortcut.shortLabel?.toString().orEmpty() else PinnedShortcuts.label(shortcut),
                intentExtras = extras,
            )
        }

        /**
         * Reads the ShortcutTrampoline extras when the intents are visible. Android strips shortcut
         * intents for launchers, so the id `<hostUuid><appId>` and label `<AppName> (<PCName>)` are the
         * fallback; HDR is then unknown and reported as false.
         */
        fun parseShortcut(fields: ShortcutFields): PinnedApp? =
            parseIntentExtras(fields.intentExtras, fields.label) ?: parsePinnedShortcut(fields.id, fields.label)

        fun parsePinnedShortcut(shortcutId: String, label: String): PinnedApp? {
            if (shortcutId.length <= UUID_LENGTH) return null
            val hostUuid = shortcutId.substring(0, UUID_LENGTH)
            val appId = shortcutId.substring(UUID_LENGTH)
            if (!isUuid(hostUuid) || !isAppId(appId)) return null

            val (appName, hostName) = splitLabel(label)
            return PinnedApp(hostUuid, hostName, appId, appName.ifBlank { "Moonlight app $appId" })
        }

        fun posterUri(hostUuid: String, appId: String): String =
            "content://poster.${Integrations.moonlightClient}/boxart/$hostUuid/$appId"

        fun entry(app: PinnedApp): DiscoveredGame = entry(app.hostUuid, app.hostName, app.appId, app.appName, app.hdr)

        fun entry(hostUuid: String, hostName: String?, appId: String, appName: String, hdr: Boolean): DiscoveredGame {
            val extras = buildMap {
                put(Integrations.MOONLIGHT_EXTRA_UUID, hostUuid)
                if (!hostName.isNullOrBlank()) put(Integrations.MOONLIGHT_EXTRA_NAME, hostName)
                put(Integrations.MOONLIGHT_EXTRA_APP_ID, appId)
                put(Integrations.MOONLIGHT_EXTRA_APP_NAME, appName)
                put(Integrations.MOONLIGHT_EXTRA_HDR, hdr.toString())
            }
            return DiscoveredGame(
                id = GameIds.moonlight(hostUuid, appId),
                title = appName,
                packageName = Integrations.moonlightClient,
                componentClass = Integrations.MOONLIGHT_TRAMPOLINE,
                source = GameSource.MOONLIGHT,
                artwork = GameArtwork(coverUri = posterUri(hostUuid, appId)),
                launchExtras = extras,
            )
        }

        private fun parseIntentExtras(extras: Map<String, String>, label: String): PinnedApp? {
            val hostUuid = extras[Integrations.MOONLIGHT_EXTRA_UUID] ?: return null
            val appId = extras[Integrations.MOONLIGHT_EXTRA_APP_ID] ?: return null
            if (!isUuid(hostUuid) || !isAppId(appId)) return null
            val (labelAppName, labelHostName) = splitLabel(label)
            val appName = extras[Integrations.MOONLIGHT_EXTRA_APP_NAME]?.takeIf { it.isNotBlank() }
                ?: labelAppName.ifBlank { "Moonlight app $appId" }
            val hostName = extras[Integrations.MOONLIGHT_EXTRA_NAME]?.takeIf { it.isNotBlank() } ?: labelHostName
            val hdr = extras[Integrations.MOONLIGHT_EXTRA_HDR].toBoolean()
            return PinnedApp(hostUuid, hostName, appId, appName, hdr)
        }

        private fun splitLabel(label: String): Pair<String, String?> {
            val hostStart = label.lastIndexOf(" (")
            val hasHost = hostStart > 0 && label.endsWith(")")
            val appName = if (hasHost) label.substring(0, hostStart) else label
            val hostName = if (hasHost) label.substring(hostStart + 2, label.length - 1) else null
            return appName to hostName
        }

        @Suppress("DEPRECATION")
        private fun stringValues(bundle: Bundle): Map<String, String> =
            bundle.keySet().mapNotNull { key -> bundle.get(key)?.let { key to it.toString() } }.toMap()

        private fun isAppId(value: String): Boolean = value.isNotEmpty() && value.all(Char::isDigit)

        private fun isUuid(value: String): Boolean =
            try {
                UUID.fromString(value).toString().equals(value, ignoreCase = true)
            } catch (_: IllegalArgumentException) {
                false
            }
    }
}
