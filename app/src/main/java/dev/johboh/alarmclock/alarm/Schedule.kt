package dev.johboh.alarmclock.alarm

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** Days of the week as bits: Monday is 1, Sunday is 64. */
object Days {
    const val ONCE = 0
    const val WEEKDAYS = 0b0011111
    const val WEEKEND = 0b1100000
    const val EVERY_DAY = 0b1111111

    fun bit(day: DayOfWeek): Int = 1 shl (day.value - 1)

    fun has(days: Int, day: DayOfWeek): Boolean = days and bit(day) != 0

    fun toggle(days: Int, day: DayOfWeek): Int = days xor bit(day)
}

/**
 * The first time after [after] that is [hour]:[minute] on one of [days] (or on any day, for [Days.ONCE]).
 *
 * Summer time: a time that the clock skips rings as much later as the clock moved (02:30 becomes 03:30),
 * and a time that comes twice rings the first time only.
 */
fun nextOccurrence(hour: Int, minute: Int, days: Int, after: ZonedDateTime): ZonedDateTime {
    val time = LocalTime.of(hour, minute)
    // A week and a day: today's time can have passed, with today the only day.
    for (ahead in 0L..8L) {
        val date = after.toLocalDate().plusDays(ahead)
        if (days != Days.ONCE && !Days.has(days, date.dayOfWeek)) continue
        val at = ZonedDateTime.of(date, time, after.zone)
        if (at.isAfter(after)) return at
    }
    error("No day in $days")
}

/** The first time after [after] that isn't skipped. */
fun Alarm.nextOccurrence(after: ZonedDateTime): Long {
    var at = nextOccurrence(hour, minute, days, after)
    while (at.toLocalDate().toEpochDay() in skippedDays) at = nextOccurrence(hour, minute, days, at)
    return at.toInstant().toEpochMilli()
}

/** The skipped times after [after], in order. */
fun Alarm.skippedTimes(after: Long, zone: ZoneId = ZoneId.systemDefault()): List<Long> =
    if (enabled) skippedDays.map { timeOn(it, zone) }.filter { it > after } else emptyList()

/** The time in the same minute as [at] that this alarm has after [now], skipped or not. Null if it has none. */
fun Alarm.occurrenceAt(at: Long, now: ZonedDateTime): Long? {
    if (!enabled) return null
    val day = dayOf(at, now.zone)
    val time = when {
        !repeats -> nextAt
        Days.has(days, LocalDate.ofEpochDay(day).dayOfWeek) -> timeOn(day, now.zone)
        else -> null
    }
    return time?.takeIf { it > now.toInstant().toEpochMilli() && it / 60_000 == at / 60_000 }
}

/** Whether a snooze of this alarm ends in the same minute as [at], and hasn't yet. */
fun Alarm.isSnoozedUntil(at: Long, now: ZonedDateTime): Boolean =
    enabled && snoozedUntil != null && snoozedUntil > now.toInstant().toEpochMilli() && snoozedUntil / 60_000 == at / 60_000

fun Alarm.isSkippedAt(at: Long, zone: ZoneId): Boolean = dayOf(at, zone) in skippedDays

/** The day of [at], counted from 1970. */
fun dayOf(at: Long, zone: ZoneId): Long = Instant.ofEpochMilli(at).atZone(zone).toLocalDate().toEpochDay()

private fun Alarm.timeOn(day: Long, zone: ZoneId): Long =
    ZonedDateTime.of(LocalDate.ofEpochDay(day), LocalTime.of(hour, minute), zone).toInstant().toEpochMilli()
