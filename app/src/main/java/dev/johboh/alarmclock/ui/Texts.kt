package dev.johboh.alarmclock.ui

import android.content.Context
import android.text.format.DateFormat
import dev.johboh.alarmclock.alarm.Days
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.time.temporal.WeekFields
import java.util.Locale

/** "Once", "Every day", "Weekdays", "Weekends", or the days: "Mon, Wed". In the order of the [locale]'s week. */
fun repeatText(days: Int, locale: Locale = Locale.getDefault()): String = when (days) {
    Days.ONCE -> "Once"
    Days.EVERY_DAY -> "Every day"
    Days.WEEKDAYS -> "Weekdays"
    Days.WEEKEND -> "Weekends"
    else -> weekOf(locale).filter { Days.has(days, it) }.joinToString { it.getDisplayName(TextStyle.SHORT, Locale.ENGLISH) }
}

/** The days of the week, from the one it starts with in [locale]. */
fun weekOf(locale: Locale = Locale.getDefault()): List<DayOfWeek> {
    val first = WeekFields.of(locale).firstDayOfWeek
    return List(7) { first.plus(it.toLong()) }
}

/** How long until something in [ms]: "in 7 h 20 min", "in 2 days 3 h". Rounded up, as a clock that shows no seconds. */
fun untilText(ms: Long): String {
    val minutes = (ms + 59_999) / 60_000
    val days = minutes / (24 * 60)
    val hours = minutes / 60 % 24
    val rest = minutes % 60
    fun unit(n: Long, name: String) = if (n == 0L) null else "$n $name"
    val parts = when {
        minutes <= 0 -> return "now"
        days > 0 -> listOf(unit(days, if (days == 1L) "day" else "days"), unit(hours, "h"))
        else -> listOf(unit(hours, "h"), unit(rest, "min"))
    }
    return "in " + parts.filterNotNull().joinToString(" ")
}

/** "Today", "Tomorrow", or the day: "Mon 28 Dec". */
fun dayText(at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    // Not LocalDate.ofInstant: Android 11 doesn't have it.
    val day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return when (ChronoUnit.DAYS.between(today, day)) {
        0L -> "Today"
        1L -> "Tomorrow"
        -1L -> "Yesterday"
        else -> day.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH))
    }
}

/**
 * When an alarm rings next and what it leaves out: "Tomorrow", "skipping tomorrow and Sat 26 Dec, rings next Sun 27 Dec",
 * or "Tomorrow, but skipping Sat 26 Dec". [skipped] is in order.
 */
fun nextText(next: Long, skipped: List<Long>, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    fun days(times: List<Long>) = times.map { inSentence(dayText(it, now, zone)) }
        .let { if (it.size < 2) it.joinToString() else it.dropLast(1).joinToString() + " and " + it.last() }
    val (before, after) = skipped.partition { it < next }
    val day = dayText(next, now, zone)
    return (if (before.isEmpty()) day else "skipping ${days(before)}, rings next ${inSentence(day)}") + if (after.isEmpty()) "" else ", but skipping ${days(after)}"
}

/** "today", but "Mon 28 Dec". */
fun inSentence(day: String) = if (day.contains(' ')) day else day.lowercase()

/** "07:00" or "7:00 AM", as the phone is set. */
fun formatTime(context: Context, hour: Int, minute: Int): String {
    val pattern = if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a"
    return LocalTime.of(hour, minute).format(DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH))
}

fun formatTime(context: Context, at: Long): String {
    val time = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
    return formatTime(context, time.hour, time.minute)
}

/** "today 07:00", "Mon 28 Dec 07:00". */
fun formatDayAndTime(context: Context, at: Long, now: Long = System.currentTimeMillis()): String =
    inSentence(dayText(at, now)) + " " + formatTime(context, at)
