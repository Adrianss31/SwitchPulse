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
}
