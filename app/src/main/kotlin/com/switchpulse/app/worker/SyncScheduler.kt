package com.switchpulse.app.worker

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.time.Duration
import java.time.ZonedDateTime
import java.util.Locale
import java.util.concurrent.TimeUnit

object SyncScheduler {

    private const val PERIODIC_WORK_NAME = "switchpulse_periodic_deals_sync"
    private const val IMMEDIATE_WORK_NAME = "switchpulse_immediate_deals_sync"

    fun schedulePeriodic(
        context: Context,
        intervalHours: Int,
        preferredHour: Int = 8,
        preferredMinute: Int = 0,
        replaceExisting: Boolean = false
    ) {
        val safeHours = intervalHours.coerceAtLeast(1)
        val initialDelayMs = computeInitialDelayMs(
            intervalHours = safeHours,
            preferredHour = preferredHour,
            preferredMinute = preferredMinute
        )
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        // Keep the flex window small (1h) so executions stay close to the scheduled slot
        // (e.g. a nightly 03:00 sync) instead of drifting anywhere inside the whole period.
        val flexHours = minOf(1L, safeHours.toLong())
        val request = PeriodicWorkRequestBuilder<DealsSyncWorker>(
            safeHours.toLong(),
            TimeUnit.HOURS,
            flexHours,
            TimeUnit.HOURS
        )
            .setInitialDelay(initialDelayMs, TimeUnit.MILLISECONDS)
            .setConstraints(constraints)
            .build()

        val policy = if (replaceExisting) {
            ExistingPeriodicWorkPolicy.UPDATE
        } else {
            ExistingPeriodicWorkPolicy.KEEP
        }

        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            policy,
            request
        )
    }

    fun triggerImmediate(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = OneTimeWorkRequestBuilder<DealsSyncWorker>()
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            IMMEDIATE_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    /**
     * Computes the delay in milliseconds until the next scheduled slot aligned to
     * [preferredHour]:[preferredMinute] repeating every [intervalHours].
     * Example: interval=12h, preferred=08:00 -> slots at 08:00 and 20:00.
     */
    internal fun computeInitialDelayMs(
        intervalHours: Int,
        preferredHour: Int,
        preferredMinute: Int,
        now: ZonedDateTime = ZonedDateTime.now()
    ): Long {
        val safeHours = intervalHours.coerceAtLeast(1).toLong()
        val safeHour = preferredHour.coerceIn(0, 23)
        val safeMinute = preferredMinute.coerceIn(0, 59)

        var slot = now.withHour(safeHour).withMinute(safeMinute).withSecond(0).withNano(0)
        // Rewind if anchor is far in the future (e.g., when interval < 24h) so we find the earliest upcoming slot.
        while (slot.minusHours(safeHours).isAfter(now.plusSeconds(30))) {
            slot = slot.minusHours(safeHours)
        }
        // Advance until the slot is strictly in the future (at least 30s ahead).
        while (!slot.isAfter(now.plusSeconds(30))) {
            slot = slot.plusHours(safeHours)
        }
        return Duration.between(now, slot).toMillis().coerceAtLeast(30_000L)
    }

    fun formatTime(hour: Int, minute: Int): String =
        String.format(Locale.ITALY, "%02d:%02d", hour.coerceIn(0, 23), minute.coerceIn(0, 59))

    fun formatScheduleSummary(intervalHours: Int, preferredHour: Int, preferredMinute: Int): String {
        val time = formatTime(preferredHour, preferredMinute)
        return if (intervalHours >= 24) {
            "Ogni giorno alle $time"
        } else {
            "Ogni $intervalHours h · dalle $time"
        }
    }
}
