package dev.johboh.alarmclock.alarm

import dev.johboh.alarmclock.hass.HassSync
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneOffset

class UpcomingTest {
    private val now = 1_000_000_000L
    private val minute = 60_000L
    private fun alarm(inMinutes: Long?, enabled: Boolean = true) =
        Alarm(hour = 7, minute = 0, days = Days.EVERY_DAY, enabled = enabled, nextAt = inMinutes?.let { now + it * minute })

    @Test fun `the next alarm within the hour`() {
        val first = alarm(20)
        assertEquals(first, upcoming(listOf(alarm(40), first, alarm(300)), now))
        assertEquals(alarm(60), upcoming(listOf(alarm(60)), now))
        assertNull(upcoming(listOf(alarm(61), alarm(null), alarm(-1), alarm(5, enabled = false)), now))
    }

    @Test fun `a snoozed alarm has a notification of its own`() {
        assertNull(upcoming(listOf(alarm(600).copy(snoozedUntil = now + 5 * minute)), now))
    }

    @Test fun `it looks again an hour before the next alarm`() {
        assertEquals(now + 40 * minute, nextCheck(listOf(alarm(300), alarm(100), alarm(30)), now, rangAt = 0))
        assertNull(nextCheck(listOf(alarm(30), alarm(100, enabled = false)), now, rangAt = 0))
    }

    @Test fun `it asks Home Assistant shortly before an alarm that it can skip`() {
        val alarm = alarm(30).copy(publish = true)
        val at = alarm.nextAt!!
        assertEquals(at - 120_000, nextCheck(listOf(alarm), now, rangAt = 0, askToSkip = true))
        assertEquals(at - 30_000, nextCheck(listOf(alarm), at - 120_000, rangAt = 0, askToSkip = true))
        assertNull(nextCheck(listOf(alarm), at - 30_000, rangAt = 0, askToSkip = true))
        assertNull(nextCheck(listOf(alarm.copy(publish = false)), now, rangAt = 0, askToSkip = true))
        // Not before the end of a snooze, which Home Assistant knows nothing about.
        val snoozed = alarm(30).copy(publish = true, snoozedUntil = now + 10 * minute)
        assertEquals(at - 120_000, nextCheck(listOf(snoozed), now, rangAt = 0, askToSkip = true))
    }

    @Test fun `it looks again when a time needn't be held any more`() {
        assertEquals(now - minute + HassSync.HOLD_MS, nextCheck(listOf(alarm(300)), now, rangAt = now - minute))
        // 1_000_000_000 is 12 January 1970, 13:46:40 in UTC: 11 days after the first.
        val skipping = alarm(300).copy(hour = 13, minute = 50, skippedDays = listOf(11))
        val skipped = (11 * 24 * 60 + 13 * 60 + 50) * minute
        assertEquals(skipped + HassSync.HOLD_MS, nextCheck(listOf(skipping), now, rangAt = 0, zone = ZoneOffset.UTC))
        assertEquals(skipped + HassSync.HOLD_MS, nextCheck(listOf(skipping), skipped + 1_000, rangAt = 0, zone = ZoneOffset.UTC))
    }
}
