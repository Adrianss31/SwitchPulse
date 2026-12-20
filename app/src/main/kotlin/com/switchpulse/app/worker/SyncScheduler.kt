package com.switchpulse.app.worker

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.time.Duration
import java.time.ZonedDateTime
import java.util.Locale
import java.util.concurrent.TimeUnit

object SyncScheduler {

    private const val LEGACY_PERIODIC_WORK_NAME = "switchpulse_periodic_deals_sync"
    private const val SCHEDULED_WORK_NAME = "switchpulse_scheduled_deals_sync"
    private const val IMMEDIATE_WORK_NAME = "switchpulse_immediate_deals_sync"

    /**
     * Schedules the next sync anchored to [preferredHour]:[preferredMinute] repeating every
     * [intervalHours]. Uses a self-reanchoring [OneTimeWorkRequest] chain (re-scheduled by
     * [DealsSyncWorker] after each run) instead of WorkManager's `PeriodicWorkRequest` + flex
     * window so Doze delays or retries never cause permanent cumulative schedule drift.
     */
    fun schedulePeriodic(
        context: Context,
        intervalHours: Int,
        preferredHour: Int = 8,
        preferredMinute: Int = 0,
        replaceExisting: Boolean = false,
        minLeadSeconds: Long = 30L
    ) {
        val safeHours = intervalHours.coerceAtLeast(1)
        val initialDelayMs = computeInitialDelayMs(
            intervalHours = safeHours,
            preferredHour = preferredHour,
            preferredMinute = preferredMinute,
            minLeadSeconds = minLeadSeconds
        )
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = OneTimeWorkRequestBuilder<DealsSyncWorker>()
            .setInitialDelay(initialDelayMs, TimeUnit.MILLISECONDS)
            .setConstraints(constraints)
            .build()

        val policy = if (replaceExisting) {
            ExistingWorkPolicy.REPLACE
        } else {
            ExistingWorkPolicy.KEEP
        }

        val wm = WorkManager.getInstance(context)
        // Cancel any legacy PeriodicWorkRequest that could have drifted away from preferredHour.
        wm.cancelUniqueWork(LEGACY_PERIODIC_WORK_NAME)
        wm.enqueueUniqueWork(
            SCHEDULED_WORK_NAME,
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
        now: ZonedDateTime = ZonedDateTime.now(),
        minLeadSeconds: Long = 30L
    ): Long {
        val safeHours = intervalHours.coerceAtLeast(1).toLong()
        val safeHour = preferredHour.coerceIn(0, 23)
        val safeMinute = preferredMinute.coerceIn(0, 59)
        val safeLead = minLeadSeconds.coerceAtLeast(30L)
        val cutoff = now.plusSeconds(safeLead)

        var slot = now.withHour(safeHour).withMinute(safeMinute).withSecond(0).withNano(0)
        // Rewind if anchor is far in the future (e.g., when interval < 24h) so we find the earliest upcoming slot.
        while (slot.minusHours(safeHours).isAfter(cutoff)) {
            slot = slot.minusHours(safeHours)
        }
        // Advance until the slot is strictly in the future beyond the lead buffer.
        while (!slot.isAfter(cutoff)) {
            slot = slot.plusHours(safeHours)
        }
        return Duration.between(now, slot).toMillis().coerceAtLeast(safeLead * 1000L)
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
