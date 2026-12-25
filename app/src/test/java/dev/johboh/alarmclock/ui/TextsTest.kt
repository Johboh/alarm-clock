package dev.johboh.alarmclock.ui

import dev.johboh.alarmclock.alarm.Days
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

class TextsTest {
    private val sweden = Locale.forLanguageTag("sv-SE")
    private val zone = ZoneId.of("Europe/Stockholm")
    private val now = ms("2026-12-24T21:00")

    private fun ms(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    @Test fun repeat() {
        assertEquals("Once", repeatText(Days.ONCE, sweden))
        assertEquals("Every day", repeatText(Days.EVERY_DAY, sweden))
        assertEquals("Weekdays", repeatText(Days.WEEKDAYS, sweden))
        assertEquals("Weekends", repeatText(Days.WEEKEND, sweden))
        val some = Days.bit(DayOfWeek.MONDAY) or Days.bit(DayOfWeek.WEDNESDAY) or Days.bit(DayOfWeek.SUNDAY)
        assertEquals("Mon, Wed, Sun", repeatText(some, sweden))
        assertEquals("Sun, Mon, Wed", repeatText(some, Locale.US))
    }

    @Test fun until() {
        val minute = 60_000L
        for ((ms, text) in listOf(
            -5L to "now",
            0L to "now",
            1L to "in 1 min",
            minute to "in 1 min",
            59 * minute + 1 to "in 1 h",
            440 * minute to "in 7 h 20 min",
            24 * 60 * minute to "in 1 day",
            51 * 60 * minute + 5 * minute to "in 2 days 3 h",
        )) {
            assertEquals(text, untilText(ms))
        }
    }

    @Test fun day() {
        assertEquals("Today", dayText(ms("2026-12-24T23:59"), now, zone))
        assertEquals("Tomorrow", dayText(ms("2026-12-25T00:00"), now, zone))
        assertEquals("Mon 28 Dec", dayText(ms("2026-12-28T07:00"), now, zone))
    }

    @Test fun `what is skipped`() {
        fun text(next: String, vararg skipped: String) = nextText(ms(next), skipped.map(::ms), now, zone)
        assertEquals("Tomorrow", text("2026-12-25T07:00"))
        assertEquals("skipping tomorrow, rings next Mon 28 Dec", text("2026-12-28T07:00", "2026-12-25T07:00"))
        assertEquals("skipping tomorrow and Sat 26 Dec, rings next Sun 27 Dec", text("2026-12-27T07:00", "2026-12-25T07:00", "2026-12-26T07:00"))
        assertEquals("Tomorrow, but skipping Sun 27 Dec", text("2026-12-25T07:00", "2026-12-27T07:00"))
        assertEquals("skipping tomorrow, rings next Sat 26 Dec, but skipping Sun 27 Dec", text("2026-12-26T07:00", "2026-12-25T07:00", "2026-12-27T07:00"))
    }
}
