package dev.odinportal.lumen.home.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.lazy.rememberLazyListState
import dev.odinportal.lumen.home.ui.rememberSettingsRowSteps
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.odinportal.lumen.core.capability.CapabilityReport
import dev.odinportal.lumen.core.capability.CapabilityStatus
import dev.odinportal.lumen.home.input.InputAction
import dev.odinportal.lumen.home.shell.BackStackEntry
import dev.odinportal.lumen.home.shell.Hint
import dev.odinportal.lumen.home.shell.HintSet
import dev.odinportal.lumen.home.shell.ShellController
import dev.odinportal.lumen.home.shell.rememberScreenFocus
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.LumenColors
import dev.odinportal.lumen.home.ui.SettingsItem
import dev.odinportal.lumen.home.ui.SettingsScreenFrame
import dev.odinportal.lumen.home.ui.isFocusable
import dev.odinportal.lumen.home.ui.label
import dev.odinportal.lumen.privileged.PrivilegedState
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun formatClockTime(millis: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(millis))

fun CapabilityStatus.word(): String = when (this) {
    CapabilityStatus.AVAILABLE -> "Available"
    CapabilityStatus.DEGRADED -> "Limited"
    CapabilityStatus.UNAVAILABLE -> "Unavailable"
    CapabilityStatus.UNKNOWN -> "Unknown"
}

fun CapabilityStatus.color(colors: LumenColors): Color = when (this) {
    CapabilityStatus.AVAILABLE -> colors.success
    CapabilityStatus.DEGRADED -> colors.accentInk
    CapabilityStatus.UNAVAILABLE -> colors.warning
    CapabilityStatus.UNKNOWN -> colors.ink60
}

private data class GatewayView(val word: String, val about: String, val actionLabel: String?, val good: Boolean)

private fun PrivilegedState.view(): GatewayView = when (this) {
    PrivilegedState.NotInstalled -> GatewayView("Not installed", "Optional. Lumen works without Shizuku.", null, false)
    PrivilegedState.NotRunning -> GatewayView("Not running", "Start Shizuku, then connect.", "Connect Shizuku", false)
    PrivilegedState.PermissionRequired -> GatewayView("Needs permission", "Allow Lumen in Shizuku.", "Connect Shizuku", false)
    PrivilegedState.Connecting -> GatewayView("Connecting", "Waiting for Shizuku.", null, false)
    is PrivilegedState.Connected -> GatewayView("Running", "${info.backend}, API ${info.apiVersion}, uid ${info.uid}", null, true)
    is PrivilegedState.Failed -> GatewayView("Failed", reason, "Connect Shizuku", false)
}

@Composable
fun CapabilitiesScreen(controller: ShellController, entry: BackStackEntry) {
    val deps = controller.deps
    val colors = Lumen.colors
    val focus = rememberScreenFocus(entry)
    val gatewayState by deps.privileged.state.collectAsStateWithLifecycle()
    val lastRefresh by deps.libraryActions.lastRefresh.collectAsStateWithLifecycle()
    var probeRound by remember { mutableIntStateOf(0) }
    var report by remember { mutableStateOf<CapabilityReport?>(null) }
    var probing by remember { mutableStateOf(false) }

    OnResume { probeRound++ }
    LaunchedEffect(probeRound, gatewayState) {
        probing = true
        try {
            report = withContext(Dispatchers.Default) { deps.capabilityProbe.probe() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            controller.showNotice("System check failed", "")
        } finally {
            probing = false
        }
    }

    val gateway = gatewayState.view()
    val items = buildList {
        add(SettingsItem.Header("Library"))
        val refresh = lastRefresh
        if (refresh == null) {
            add(SettingsItem.Action("library:none", "Not refreshed yet", onActivate = null))
        } else {
            refresh.results.forEach { result ->
                val error = result.error
                val found = if (result.gameCount == 1) "1 game" else "${result.gameCount} games"
                add(
                    SettingsItem.Action(
                        key = "library:${result.source.name}",
                        label = result.source.label(),
                        about = error ?: "$found at ${formatClockTime(refresh.finishedAtMillis)}",
                        onActivate = null,
                        trailingText = if (error != null) "Failed" else "OK",
                        trailingColor = if (error != null) colors.warning else colors.success,
                    ),
                )
            }
        }
        val current = report
        add(SettingsItem.Header(current?.deviceLabel?.takeIf { it.isNotBlank() } ?: "This device"))
        when {
            current == null -> add(SettingsItem.Action("cap:loading", if (probing) "Checking…" else "Not checked yet", onActivate = null))
            current.items.isEmpty() -> add(SettingsItem.Action("cap:none", "No capabilities reported", "The capability probe returned nothing.", null))
            else -> current.items.forEach { item ->
                add(
                    SettingsItem.Action(
                        key = "cap:${item.id}",
                        label = item.label,
                        about = item.detail,
                        onActivate = null,
                        trailingText = item.status.word(),
                        trailingColor = item.status.color(colors),
                    ),
                )
            }
        }
        add(SettingsItem.Header("Privileged access"))
        add(
            SettingsItem.Action(
                key = "gateway",
                label = "Shizuku",
                about = gateway.about,
                onActivate = null,
                trailingText = gateway.word,
                trailingColor = if (gateway.good) colors.success else colors.ink70,
            ),
        )
        val actionLabel = gateway.actionLabel
        if (actionLabel != null) {
            add(
                SettingsItem.Action(
                    key = "gateway:connect",
                    label = actionLabel,
                    onActivate = {
                        if (gatewayState == PrivilegedState.PermissionRequired) deps.privileged.requestPermission()
                        else deps.privileged.reconnect()
                    },
                ),
            )
        }
        add(SettingsItem.Action("refresh", "Check again", onActivate = { probeRound++ }))
    }
    val focusable = items.filter { it.isFocusable }.map { it.key }

    InitialFocus(focus, report == null) { focusable.take(1) }

    val listState = rememberLazyListState()
    val rowSteps = rememberSettingsRowSteps(items, focus, listState)
    ScreenInput(controller, entry) { action, _ ->
        when (action) {
            InputAction.UP, InputAction.DOWN -> rowSteps.move(action, focusable.take(1))
            InputAction.CONFIRM -> focus.activateFocused()
            InputAction.LEFT, InputAction.RIGHT -> true
            else -> false
        }
    }
    ScreenHints(controller, entry, HintSet(left = listOf(Hint(InputAction.BACK, "Back")), right = listOf(Hint(InputAction.CONFIRM, "Select"))))

    SettingsScreenFrame(title = "System status", items = items, focus = focus, listState = listState)
}
