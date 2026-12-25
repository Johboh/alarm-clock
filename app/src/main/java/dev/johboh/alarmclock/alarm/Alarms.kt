package dev.johboh.alarmclock.alarm

import dev.johboh.alarmclock.log.Logger
import dev.johboh.alarmclock.log.logDuration
import dev.johboh.alarmclock.log.logTime
import dev.johboh.alarmclock.ui.repeatText
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.ZonedDateTime

/** Where the alarms are kept. */
interface AlarmStore {
    fun observeAll(): Flow<List<Alarm>>
    suspend fun all(): List<Alarm>
    suspend fun get(id: Long): Alarm?
    suspend fun insert(alarm: Alarm): Long
    suspend fun update(alarm: Alarm)
    suspend fun delete(id: Long)
}

/** Android's alarms: one for each alarm that is on. */
interface AlarmScheduler {
    fun set(id: Long, at: Long)
    fun cancel(id: Long)
}

/** What the rest of the app does about the alarms. */
interface AlarmEvents {
    /** Make a noise, now. */
    fun ring(alarm: Alarm)

    /** The phone was off (or its clock was moved) when [alarm] should have rung at [at]. */
    fun missed(alarm: Alarm, at: Long)

    /** [alarm] will not ring at [at], because it was skipped, by the user or by Home Assistant. */
    fun skipped(alarm: Alarm, at: Long)

    /** [alarm] rings at [at] after all: a skip was undone, or it was turned on again. */
    fun unskipped(alarm: Alarm, at: Long)

    /** Something about the alarms changed, perhaps the next one. [byUser]: in the app, and not by the passing of time. */
    suspend fun changed(byUser: Boolean)
}

/**
 * The alarms, and the only place that decides when they ring. Everything that changes them goes through
 * here, one at a time, and what is stored in [Alarm.ringsAt] is always what Android was told.
 */
class Alarms(
    private val store: AlarmStore,
    private val scheduler: AlarmScheduler,
    private val events: AlarmEvents,
    private val log: Logger = Logger.NONE,
    private val now: () -> ZonedDateTime = ZonedDateTime::now,
) {
    private val mutex = Mutex()

    fun observeAll(): Flow<List<Alarm>> = store.observeAll()

    suspend fun all(): List<Alarm> = store.all()

    suspend fun get(id: Long): Alarm? = store.get(id)

    /**
     * Adds [alarm] at the end of the list, or replaces it. A snooze it was in is over. A skip stays, unless
     * the alarm has another time or other days. Returns it with its id and the time it rings.
     */
    suspend fun save(alarm: Alarm): Alarm = change(byUser = true) {
        val before = store.get(alarm.id)
        if (before == null) {
            val last = store.all().maxOfOrNull { it.position } ?: 0
            val planned = alarm.copy(position = last + 1).planned()
            planned.copy(id = store.insert(planned)).also {
                scheduler.follow(it)
                log.info("${it.logName}: added. ${it.settings()}")
            }
        } else {
            val sameTimes = before.hour == alarm.hour && before.minute == alarm.minute && before.days == alarm.days
            val skipped = if (sameTimes && before.enabled) before.skippedDays else emptyList()
            alarm.copy(position = before.position).planned(skipped).also {
                put(it)
                log.info((if (before.logName == it.logName) "" else "${before.logName} is now ") + "${it.logName}: saved. ${it.settings()}")
            }
        }
    }

    /** Puts the alarms in the order of [ids]. */
    suspend fun reorder(ids: List<Long>) = mutex.withLock {
        for (alarm in store.all()) {
            val position = ids.indexOf(alarm.id) + 1
            if (position > 0 && position != alarm.position) store.update(alarm.copy(position = position))
        }
    }

    /**
     * Leaves out the one time [at] of a repeating alarm. An alarm for once is turned off. Does nothing if it doesn't
     * ring then, or is skipped then already: a notification can be tapped late, or twice.
     */
    suspend fun skip(id: Long, at: Long): Alarm? = change(byUser = true) {
        val now = now()
        val alarm = store.get(id)?.takeIf { it.occurrenceAt(at, now) != null && !it.isSkippedAt(at, now.zone) }
        val skipped = when {
            alarm == null -> null.also { log.warn("Nothing to skip: the alarm doesn't ring at ${logTime(at)} any more") }
            alarm.repeats -> alarm.copy(skippedDays = (alarm.skippedDays + dayOf(at, now.zone)).sorted()).scheduled(now).also {
                put(it)
                log.info("${it.logName}: skips ${logTime(at)}. ${it.rings()}")
            }
            else -> alarm.copy(enabled = false).planned().also {
                put(it)
                log.info("${it.logName}: skipped, and so off, as it was for once")
            }
        }
        // The time of the alarm itself: [at] can be some seconds off.
        skipped?.also { events.skipped(it, alarm!!.occurrenceAt(at, now)!!) }
    }

    /** Rings at the skipped time [at] after all. */
    suspend fun unskip(id: Long, at: Long): Alarm? = change(byUser = true) {
        val now = now()
        val alarm = store.get(id)?.takeIf { it.occurrenceAt(at, now) != null && it.isSkippedAt(at, now.zone) }
        alarm?.copy(skippedDays = alarm.skippedDays - dayOf(at, now.zone))?.scheduled(now)?.also {
            put(it)
            log.info("${it.logName}: doesn't skip ${logTime(at)} after all. ${it.rings()}")
            events.unskipped(it, at)
        }
    }

    suspend fun delete(id: Long) = change(byUser = true) {
        store.get(id)?.let { log.info("${it.logName}: deleted") }
        store.delete(id)
        scheduler.cancel(id)
    }

    suspend fun setEnabled(id: Long, enabled: Boolean): Alarm? = change(byUser = true) {
        store.get(id)?.copy(enabled = enabled)?.planned()?.also {
            put(it)
            log.info("${it.logName}: turned ${if (enabled) "on. ${it.rings()}" else "off"}")
            // The only way back for one that rings once and was skipped.
            it.nextAt?.let { at -> events.unskipped(it, at) }
        }
    }

    /**
     * Android says that the time of alarm [id] has come. Does nothing if the alarm was changed in the
     * meantime, or has rung already.
     */
    suspend fun fire(id: Long) = change(byUser = false) {
        val alarm = store.get(id)
        if (alarm == null) {
            log.warn("Android started an alarm that was deleted")
        } else if (!ringIfDue(alarm, now())) {
            // Android's alarm is used up. If it came much too early, it has to be set again.
            scheduler.follow(alarm)
            log.warn("${alarm.logName}: Android started it, but it isn't time. ${alarm.rings()}")
        }
    }

    /**
     * [alarm] rang when the phone was restarted, and nobody had answered it. Rings it again, or reports it as missed
     * if that is too long ago.
     */
    suspend fun ringAgain(alarm: Alarm) = change(byUser = false) {
        val at = alarm.ringsAt
        // Deleted or snoozed in the last moment.
        if (at == null || store.get(alarm.id)?.snoozed != false) return@change
        if (now().ms() - at <= RING_LATE_MS) {
            log.warn("${alarm.logName}: rings again, as it was interrupted before somebody answered. It was set for ${logTime(at)}")
            events.ring(alarm)
        } else {
            log.error("${alarm.logName}: missed. It was interrupted before somebody answered, and was set for ${logTime(at)}")
            events.missed(alarm, at)
        }
    }

    /** Rings again in [minutes]. Returns the alarm, or null if it was deleted while it rang. */
    suspend fun snooze(id: Long, minutes: Int): Alarm? = change(byUser = false) {
        val until = now().plusMinutes(minutes.toLong()).ms()
        store.get(id)?.copy(enabled = true, snoozedUntil = until)?.also {
            put(it)
            log.info("${it.logName}: snoozed until ${logTime(until)}")
        }
    }

    /** Ends a snooze: the alarm rings at its next ordinary time, or was for once and is done. */
    suspend fun cancelSnooze(id: Long): Alarm? = change(byUser = false) {
        store.get(id)?.takeIf { it.snoozed }?.done(now())?.also {
            put(it)
            log.info("${it.logName}: snooze ended. ${it.rings()}")
        }
    }

    /**
     * Tells Android about every alarm again: it forgets them at a restart, and a new time zone or clock
     * moves them. Rings those that came due in the meantime, or reports them as missed. Not when the alarms
     * are [restored] from a backup: what came due before that is not from this phone.
     */
    suspend fun reschedule(restored: Boolean = false) = change(byUser = false) {
        val now = now()
        for (alarm in store.all().filter { it.enabled }) {
            val overdue = (alarm.ringsAt ?: continue) <= now.ms()
            when {
                restored && overdue -> put(alarm.done(now))
                ringIfDue(alarm, now) -> {}
                // Snoozed, and was for once. The end of a snooze is a moment, not a time of day.
                alarm.nextAt == null -> put(alarm)
                else -> put(alarm.scheduled(now))
            }
        }
        val on = store.all().filter { it.ringsAt != null }
        val next = on.minByOrNull { it.ringsAt!! }
        log.info(
            (if (restored) "The alarms came back from a backup. " else "") +
                if (next == null) "No alarm is on" else "Set again: ${on.size} ${if (on.size == 1) "alarm" else "alarms"}. Next: ${next.logName}, ${logTime(next.ringsAt!!)}",
        )
    }

    /** False when [alarm] is not due yet. */
    private suspend fun ringIfDue(alarm: Alarm, now: ZonedDateTime): Boolean {
        val at = alarm.ringsAt
        val late = now.ms() - (at ?: return false)
        if (!alarm.enabled || late < -EARLY_MS) return false
        // Before the noise: if anything fails after this, the next one is safe. Counted from the time it was
        // due, or one that came a moment early would ring twice.
        put(alarm.done(if (late < 0) Instant.ofEpochMilli(at).atZone(now.zone) else now))
        val snoozed = if (alarm.snoozed) ", after a snooze" else ""
        if (late <= RING_LATE_MS) {
            events.ring(alarm)
            if (late < LATE_MS) {
                log.info("${alarm.logName}: rings$snoozed, ${logDuration(late.coerceAtLeast(0))} after its time")
            } else {
                log.warn("${alarm.logName}: rings ${logDuration(late)} late$snoozed. It was set for ${logTime(at)}")
            }
        } else {
            events.missed(alarm, at)
            log.error("${alarm.logName}: missed. It was set for ${logTime(at)}, ${logDuration(late)} ago. The phone was off, its clock was changed, or the app was stopped")
        }
        return true
    }

    /** For the log: what it is set to. */
    private fun Alarm.settings(): String =
        repeatText(days) + (if (publish) ", for Home Assistant" + (if (entityId.isBlank()) "" else " ($entityId)") else "") + ". " + rings()

    private fun Alarm.rings(): String = ringsAt?.let { "Rings ${logTime(it)}" } ?: "It is off"

    /** As it is after ringing: waiting for its next day, or off. */
    private fun Alarm.done(now: ZonedDateTime): Alarm =
        if (repeats) copy(snoozedUntil = null).scheduled(now) else copy(enabled = false).planned()

    /** As it is when the user has just set it. */
    private fun Alarm.planned(skipped: List<Long> = emptyList()): Alarm {
        val clean = copy(nextAt = null, snoozedUntil = null, skippedDays = if (enabled) skipped else emptyList())
        return if (enabled) clean.scheduled(now()) else clean
    }

    /** With the time that follows [now], without the skipped days that are over. */
    private fun Alarm.scheduled(now: ZonedDateTime): Alarm {
        val today = now.toLocalDate().toEpochDay()
        val clean = copy(skippedDays = if (repeats) skippedDays.filter { it >= today } else emptyList())
        return clean.copy(nextAt = clean.nextOccurrence(now))
    }

    private fun ZonedDateTime.ms(): Long = toInstant().toEpochMilli()

    private suspend fun put(alarm: Alarm) {
        store.update(alarm)
        scheduler.follow(alarm)
    }

    private fun AlarmScheduler.follow(alarm: Alarm) {
        val at = alarm.ringsAt
        if (at == null) cancel(alarm.id) else set(alarm.id, at)
    }

    private suspend fun <T> change(byUser: Boolean, block: suspend () -> T): T =
        mutex.withLock { block() }.also { events.changed(byUser) }

    companion object {
        /** Later than this it is no use to ring: the alarm is reported as missed instead. */
        const val RING_LATE_MS = 30 * 60 * 1000L

        /** Android's clocks don't agree to the millisecond. */
        const val EARLY_MS = 2_000L

        /** From here on the log calls it late. */
        const val LATE_MS = 5_000L
    }
}
