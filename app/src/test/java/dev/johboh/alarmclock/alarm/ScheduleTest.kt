package dev.johboh.alarmclock.alarm

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

class ScheduleTest {
    private val stockholm = ZoneId.of("Europe/Stockholm")

    private fun at(text: String): ZonedDateTime = LocalDateTime.parse(text).atZone(stockholm)

    private fun next(hour: Int, minute: Int, days: Int, after: String) = nextOccurrence(hour, minute, days, at(after)).toLocalDateTime().toString()

    // 2026-12-24 is a Thursday.

    @Test fun `once is today, or tomorrow when the time has passed`() {
        assertEquals("2026-12-24T07:00", next(7, 0, Days.ONCE, "2026-12-24T06:59:59"))
        assertEquals("2026-12-25T07:00", next(7, 0, Days.ONCE, "2026-12-24T07:00:00"))
        assertEquals("2026-12-25T07:00", next(7, 0, Days.ONCE, "2026-12-24T21:30:00"))
    }

    @Test fun `weekdays skip the weekend`() {
        assertEquals("2026-12-25T07:00", next(7, 0, Days.WEEKDAYS, "2026-12-24T07:00"))
        assertEquals("2026-12-28T07:00", next(7, 0, Days.WEEKDAYS, "2026-12-25T07:00"))
        assertEquals("2026-12-28T07:00", next(7, 0, Days.WEEKDAYS, "2026-12-27T23:59"))
    }

    @Test fun `every day crosses the year`() {
        assertEquals("2027-01-01T00:00", next(0, 0, Days.EVERY_DAY, "2026-12-31T00:00"))
    }

    @Test fun `one day a week comes back in a week`() {
        val thursday = Days.bit(DayOfWeek.THURSDAY)
        assertEquals("2026-12-24T07:00", next(7, 0, thursday, "2026-12-24T06:00"))
        assertEquals("2026-12-31T07:00", next(7, 0, thursday, "2026-12-24T07:00"))
        assertEquals("2026-12-31T07:00", next(7, 0, thursday, "2026-12-24T08:00"))
    }

    @Test fun `a time that summer time skips rings an hour later`() {
        assertEquals("2027-03-28T03:30", next(2, 30, Days.EVERY_DAY, "2027-03-27T12:00"))
        assertEquals("2027-03-29T02:30", next(2, 30, Days.EVERY_DAY, "2027-03-28T03:30"))
    }

    @Test fun `a time that comes twice rings once`() {
        val first = nextOccurrence(2, 30, Days.EVERY_DAY, at("2026-10-24T12:00"))
        assertEquals("2026-10-25T02:30+02:00[Europe/Stockholm]", first.toString())
        assertEquals("2026-10-26T02:30+01:00[Europe/Stockholm]", nextOccurrence(2, 30, Days.EVERY_DAY, first).toString())
    }

    @Test fun `the time of day stays when the clocks change`() {
        assertEquals("2026-10-25T07:00", next(7, 0, Days.EVERY_DAY, "2026-10-24T07:00"))
    }

    @Test fun `days are toggled one by one`() {
        val none = DayOfWeek.entries.take(5).fold(Days.WEEKDAYS) { days, day -> Days.toggle(days, day) }
        assertEquals(Days.ONCE, none)
        assertEquals(Days.EVERY_DAY, Days.WEEKDAYS or Days.WEEKEND)
    }
}
