package com.switchpulse.app.worker

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class SyncSchedulerTest {

    private val zone = ZoneId.of("Europe/Rome")

    @Test
    fun `computeInitialDelayMs schedules same-day slot when preferred time is ahead`() {
        val now = ZonedDateTime.of(2026, 12, 9, 7, 30, 0, 0, zone)
        val delayMs = SyncScheduler.computeInitialDelayMs(
            intervalHours = 24,
            preferredHour = 8,
            preferredMinute = 0,
            now = now
        )
        assertEquals(30L * 60L * 1000L, delayMs)
    }

    @Test
    fun `computeInitialDelayMs schedules next-day slot for 24h interval when preferred time passed`() {
        val now = ZonedDateTime.of(2026, 12, 9, 8, 15, 0, 0, zone)
        val delayMs = SyncScheduler.computeInitialDelayMs(
            intervalHours = 24,
            preferredHour = 8,
            preferredMinute = 0,
            now = now
        )
        val expectedMs = (23L * 60L + 45L) * 60L * 1000L
        assertEquals(expectedMs, delayMs)
    }

    @Test
    fun `computeInitialDelayMs aligns 12h interval to second daily slot`() {
        val now = ZonedDateTime.of(2026, 12, 9, 11, 0, 0, 0, zone)
        val delayMs = SyncScheduler.computeInitialDelayMs(
            intervalHours = 12,
            preferredHour = 8,
            preferredMinute = 0,
            now = now
        )
        // Next slot after 11:00 for 08:00 every 12h is 20:00 (9 hours ahead).
        assertEquals(9L * 60L * 60L * 1000L, delayMs)
    }

    @Test
    fun `computeInitialDelayMs rewinds 6h interval to earliest upcoming slot`() {
        val now = ZonedDateTime.of(2026, 12, 9, 9, 0, 0, 0, zone)
        val delayMs = SyncScheduler.computeInitialDelayMs(
            intervalHours = 6,
            preferredHour = 22,
            preferredMinute = 0,
            now = now
        )
        // Slots anchored at 22:00 every 6h: 04:00, 10:00, 16:00, 22:00 -> next after 09:00 is 10:00 (1h).
        assertEquals(60L * 60L * 1000L, delayMs)
    }

    @Test
    fun `formatScheduleSummary formats daily and periodic schedules cleanly`() {
        assertEquals("Ogni giorno alle 08:30", SyncScheduler.formatScheduleSummary(24, 8, 30))
        assertEquals("Ogni 12 h · dalle 08:00", SyncScheduler.formatScheduleSummary(12, 8, 0))
    }

    @Test
    fun `computeInitialDelayMs re-anchors cleanly after Doze delay and avoids double-fire near slot`() {
        // After a Doze-delayed run completing at 08:15, next 06:00 slot is 21h45m away (no drift).
        val afterDoze = ZonedDateTime.of(2026, 12, 20, 8, 15, 0, 0, zone)
        val delayAfterDoze = SyncScheduler.computeInitialDelayMs(
            intervalHours = 24,
            preferredHour = 6,
            preferredMinute = 0,
            now = afterDoze,
            minLeadSeconds = 300L
        )
        assertEquals((21L * 60L + 45L) * 60L * 1000L, delayAfterDoze)

        // If a run finishes 2 minutes before 06:00, the 5-minute lead skips today's 06:00 -> tomorrow 06:00.
        val justBefore = ZonedDateTime.of(2026, 12, 20, 5, 58, 0, 0, zone)
        val delayNextDay = SyncScheduler.computeInitialDelayMs(
            intervalHours = 24,
            preferredHour = 6,
            preferredMinute = 0,
            now = justBefore,
            minLeadSeconds = 300L
        )
        assertEquals((24L * 60L + 2L) * 60L * 1000L, delayNextDay)
    }
}
