package dev.odinportal.lumen.home.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import dev.odinportal.lumen.core.diagnostics.LumenLog
import dev.odinportal.lumen.core.metadata.IngestState
import dev.odinportal.lumen.home.LumenApp
import dev.odinportal.lumen.home.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import dev.odinportal.lumen.core.metadata.IngestPolicy

/**
 * Keeps the game media downloads going while the device sleeps (user, 2026-12-07): a data-sync foreground service holding a
 * partial wake lock, which also keeps network access through Doze. Started when Lumen leaves the screen because the
 * screen went off with downloads under way; it stops itself when the downloads finish or pause (a game, battery saver,
 * offline, the player's Pause), when Lumen is back in front, or when Android's daily data-sync allowance runs out.
 * Its notification shows the progress (Android requires one).
 */
class AsleepDownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watch: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val state = LumenApp.graph(this).metadataRepository.ingestState
        val started = runCatching {
            startForeground(NOTIFICATION_ID, notification(state.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        }
        if (started.isFailure) {
            LumenLog.w(TAG, "Couldn't keep downloading asleep", started.exceptionOrNull()?.message)
            stopSelf()
            return START_NOT_STICKY
        }
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Lumen:media-downloads")
                .apply { acquire(MAX_HOLD_MS) }
        }
        if (watch == null) {
            watch = scope.launch {
                state.collectLatest { now ->
                    if (now !is IngestState.Running) {
                        // only a real end stops it: Wi-Fi dropping for a moment as the device sleeps pauses the queue as
                        // "offline" until its retry, and a pass ends between batches; stopping then let go of the wake
                        // lock and the downloads never came back (user 2026-12-07)
                        val offline = now is IngestState.Paused && now.reason == IngestPolicy.PAUSE_OFFLINE
                        if (offline) return@collectLatest
                        delay(STOP_AFTER_MS)
                        stopSelf()
                    } else {
                        // the progress only where Android lets Lumen post notifications (Android 13's runtime permission)
                        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(now))
                        }
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15's daily data-sync allowance ran out. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        super.onDestroy()
    }

    private fun notification(state: IngestState): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Game media downloads", NotificationManager.IMPORTANCE_LOW))
        }
        val running = state as? IngestState.Running
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_sym_downloading)
            .setContentTitle("Downloading game media")
            .setContentText(running?.let { "${it.done} of ${it.total}" + (it.currentTitle?.let { t -> " · $t" } ?: "") })
            .apply { if (running != null && running.total > 0) setProgress(running.total, running.done, false) }
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    companion object {
        private const val TAG = "LumenDownloads"
        private const val CHANNEL = "media_downloads"
        private const val NOTIFICATION_ID = 4107

        /** A safety cap on the wake lock; the service lets go as soon as the downloads stop. */
        private const val MAX_HOLD_MS = 3L * 60 * 60 * 1000

        /** How long the downloads must stay stopped (not just offline for a moment) before the service lets go. */
        private const val STOP_AFTER_MS = 30_000L

        /** Keeps the downloads going while asleep; quietly does nothing when Android won't allow it. */
        fun start(context: Context) {
            runCatching { context.startForegroundService(Intent(context, AsleepDownloadService::class.java)) }
                .onFailure { LumenLog.w(TAG, "Couldn't keep downloading asleep", it.message) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, AsleepDownloadService::class.java))
        }
    }
}
