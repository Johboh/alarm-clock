package dev.johboh.alarmclock.alarm

import java.time.DayOfWeek
import java.time.LocalTime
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

fun Alarm.nextOccurrence(after: ZonedDateTime): Long =
    nextOccurrence(hour, minute, days, after).toInstant().toEpochMilli()
