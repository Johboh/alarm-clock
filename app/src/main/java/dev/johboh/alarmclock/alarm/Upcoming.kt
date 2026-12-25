package dev.johboh.alarmclock.alarm

import dev.johboh.alarmclock.hass.HassSync
import dev.johboh.alarmclock.hass.SKIP_CHECKS_MS
import java.time.ZoneId

/** How long before an alarm its notification comes, with the button to skip it. */
const val UPCOMING_MS = 60 * 60 * 1000L

/** The alarm that is next, if it rings within the hour. A snoozed one has a notification of its own. */
fun upcoming(alarms: List<Alarm>, now: Long): Alarm? =
    alarms.filter { alarm -> alarm.enabled && alarm.nextAt.let { it != null && it > now && it - now <= UPCOMING_MS } }.minByOrNull { it.nextAt!! }

/**
 * The first time after [now] at which something other than ringing is to be done, or null: an alarm is an hour
 * away, or the time of a ringing alarm ([rangAt]) or a skipped one needn't be held for Home Assistant any more.
 * With [askToSkip] also just before an alarm that Home Assistant can skip, which a snooze is not.
 */
fun nextCheck(alarms: List<Alarm>, now: Long, rangAt: Long, askToSkip: Boolean = false, zone: ZoneId = ZoneId.systemDefault()): Long? {
    val on = alarms.filter { it.enabled }
    val held = on.flatMap { it.skippedTimes(after = now - HassSync.HOLD_MS, zone) } + rangAt
    val ask = if (!askToSkip) emptyList() else on.filter { it.publish }.mapNotNull { it.nextAt }.flatMap { at -> SKIP_CHECKS_MS.map { at - it } }
    return (on.mapNotNull { it.nextAt?.minus(UPCOMING_MS) } + held.map { it + HassSync.HOLD_MS } + ask).filter { it > now }.minOrNull()
}
