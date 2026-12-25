package dev.johboh.alarmclock.alarm

import dev.johboh.alarmclock.hass.HassSync
import dev.johboh.alarmclock.hass.SKIP_CHECKS_MS

/** How long before an alarm its notification comes, with the button to skip it. */
const val UPCOMING_MS = 60 * 60 * 1000L

/** The alarm that is next, if it rings within the hour. A snoozed one has a notification of its own. */
fun upcoming(alarms: List<Alarm>, now: Long): Alarm? =
    alarms.filter { alarm -> alarm.enabled && alarm.nextAt.let { it != null && it > now && it - now <= UPCOMING_MS } }.minByOrNull { it.nextAt!! }

/**
 * The first time after [now] at which something other than ringing is to be done, or null: an alarm is an hour
 * away, or the time of an alarm that began to ring at [rangAt] needn't be held for Home Assistant any more.
 * With [askToSkip] also just before Home Assistant can skip an alarm, or end a snooze. [others] are times that have
 * to do with the alarms of other apps.
 */
fun nextCheck(alarms: List<Alarm>, now: Long, rangAt: Long, askToSkip: Boolean = false, others: List<Long> = emptyList()): Long? {
    val on = alarms.filter { it.enabled }
    val ask = if (!askToSkip) emptyList() else on.filter { it.publish }.flatMap { listOfNotNull(it.nextAt, it.snoozedUntil) }.flatMap { at -> SKIP_CHECKS_MS.map { at - it } }
    return (on.mapNotNull { it.nextAt?.minus(UPCOMING_MS) } + (rangAt + HassSync.HOLD_MS) + ask + others).filter { it > now }.minOrNull()
}
