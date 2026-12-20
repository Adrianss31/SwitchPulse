package com.switchpulse.app.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.switchpulse.app.BuildConfig
import com.switchpulse.app.MainActivity
import com.switchpulse.app.R
import com.switchpulse.app.SwitchPulseApp
import com.switchpulse.app.data.DealFilterEngine
import com.switchpulse.app.data.model.BackgroundRerankPolicy
import com.switchpulse.app.data.model.Deal
import com.switchpulse.app.data.model.LikedGame
import com.switchpulse.app.data.remote.NetworkStatus
import com.switchpulse.app.update.UpdateCheckResult

class DealsSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val container = SwitchPulseApp.containerFrom(applicationContext)
        val repository = container.repository
        val settings = repository.preferences.getSettings()

        // WorkManager constraints only guarantee a CONNECTED network, not a validated one:
        // at night a Wi-Fi association without WAN would make every DNS lookup fail.
        // Defer to WorkManager's backoff instead of burning a sync attempt on a dead network,
        // and after a few failed attempts re-anchor cleanly to the next scheduled slot.
        if (!NetworkStatus.isInternetValidated(applicationContext)) {
            return if (runAttemptCount >= MAX_RETRY_ATTEMPTS) {
                reanchorNextSlot(settings)
                Result.failure()
            } else {
                Result.retry()
            }
        }
        val allowBackgroundAi = when (settings.backgroundRerankPolicy) {
            BackgroundRerankPolicy.OFF -> false
            BackgroundRerankPolicy.ALWAYS -> true
            BackgroundRerankPolicy.WIFI_ONLY -> isOnWifiOrUnmetered()
        }
        val refreshResult = repository.refreshDeals(allowBackgroundAi = allowBackgroundAi)

        refreshResult.getOrNull()?.let { freshDeals ->
            val alerts = repository.findWishlistPriceAlerts(freshDeals, settings)
            val previouslyNotified = repository.preferences.getNotifiedPriceAlerts()
            val freshAlerts = alerts.filter { (_, deal) ->
                val prevPrice = previouslyNotified[deal.id]
                prevPrice == null || deal.discountedPriceEur < prevPrice - 0.01
            }
            if (freshAlerts.isNotEmpty()) {
                showPriceAlertNotifications(freshAlerts)
            }
            val updatedNotified = alerts.associate { (_, deal) ->
                val prev = previouslyNotified[deal.id]
                deal.id to if (prev != null) minOf(prev, deal.discountedPriceEur) else deal.discountedPriceEur
            }
            if (updatedNotified != previouslyNotified) {
                repository.preferences.saveNotifiedPriceAlerts(updatedNotified)
            }
        }

        if (settings.autoCheckUpdates && settings.githubRepo.isNotBlank()) {
            val updateResult = container.updater.checkLatestRelease(
                repoSlug = settings.githubRepo,
                currentVersionName = BuildConfig.VERSION_NAME,
                currentVersionCode = BuildConfig.VERSION_CODE
            )
            if (updateResult is UpdateCheckResult.UpdateAvailable) {
                val tag = updateResult.release.tagName
                if (tag != repository.preferences.getLastNotifiedUpdateTag()) {
                    showUpdateNotification(tag)
                    repository.preferences.saveLastNotifiedUpdateTag(tag)
                }
            }
        }

        return if (refreshResult.isSuccess) {
            reanchorNextSlot(settings)
            Result.success()
        } else if (runAttemptCount >= MAX_RETRY_ATTEMPTS) {
            reanchorNextSlot(settings)
            Result.failure()
        } else {
            Result.retry()
        }
    }

    private fun reanchorNextSlot(settings: com.switchpulse.app.data.model.FilterSettings) {
        SyncScheduler.schedulePeriodic(
            context = applicationContext,
            intervalHours = settings.syncIntervalHours,
            preferredHour = settings.syncPreferredHour,
            preferredMinute = settings.syncPreferredMinute,
            replaceExisting = true,
            minLeadSeconds = 300L
        )
    }

    private fun isOnWifiOrUnmetered(): Boolean = NetworkStatus.isOnWifiOrUnmetered(applicationContext)

    private fun showPriceAlertNotifications(alerts: List<Pair<LikedGame, Deal>>) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_PRICE_ALERTS,
            "Avvisi Prezzo Wishlist",
            NotificationManager.IMPORTANCE_DEFAULT
        )
        manager.createNotificationChannel(channel)

        alerts.take(5).forEach { (game, deal) ->
            val targetStr = game.targetPriceEur?.let { DealFilterEngine.formatEur(it) }.orEmpty()
            val priceStr = DealFilterEngine.formatEur(deal.discountedPriceEur)
            val intent = Intent(applicationContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                data = Uri.parse("switchpulse://deal/${deal.id}")
                putExtra(MainActivity.EXTRA_OPEN_DEAL_ID, deal.id)
            }
            val requestCode = NOTIF_PRICE_ALERT_BASE + (deal.id.hashCode() and 0x0FFF)
            val pendingIntent = PendingIntent.getActivity(
                applicationContext,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(applicationContext, CHANNEL_PRICE_ALERTS)
                .setSmallIcon(R.drawable.ic_stat_switchpulse)
                .setContentTitle("${deal.title} a $priceStr (-${deal.discountPercent}%)")
                .setContentText(
                    if (targetStr.isNotEmpty()) "Sotto la tua soglia di $targetStr su Nintendo eShop."
                    else "Titolo in wishlist in offerta su Nintendo eShop."
                )
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()
            NotificationManagerCompat.from(applicationContext).notify(requestCode, notification)
        }
    }

    private fun showUpdateNotification(tagName: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_UPDATES,
            "Aggiornamenti SwitchPulse",
            NotificationManager.IMPORTANCE_LOW
        )
        manager.createNotificationChannel(channel)

        val intent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_UPDATES, true)
        }
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            1001,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_UPDATES)
            .setSmallIcon(R.drawable.ic_stat_switchpulse)
            .setContentTitle("Nuova versione disponibile ($tagName)")
            .setContentText("Tocca per scaricare e installare l'aggiornamento da GitHub.")
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        NotificationManagerCompat.from(applicationContext).notify(NOTIF_UPDATE_ID, notification)
    }

    companion object {
        private const val CHANNEL_UPDATES = "switchpulse_updates"
        private const val CHANNEL_PRICE_ALERTS = "switchpulse_price_alerts"
        private const val NOTIF_UPDATE_ID = 4201
        private const val NOTIF_PRICE_ALERT_BASE = 5000
        private const val MAX_RETRY_ATTEMPTS = 4
        const val EXTRA_OPEN_UPDATES = "open_updates"
    }
}
