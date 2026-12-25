package dev.johboh.alarmclock.alarm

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
            planned.copy(id = store.insert(planned)).also { scheduler.follow(it) }
        } else {
            val sameTimes = before.hour == alarm.hour && before.minute == alarm.minute && before.days == alarm.days
            val skipped = before.skippedAt.takeIf { sameTimes && before.enabled }
            alarm.copy(position = before.position).planned(skipped).also { put(it) }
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
     * Leaves out the time that a repeating alarm rings next, which is [at]. An alarm for once is turned off.
     * Does nothing if it doesn't ring then any more: a notification can be tapped late.
     */
    suspend fun skip(id: Long, at: Long): Alarm? = change(byUser = true) {
        val alarm = store.get(id)?.takeIf { it.enabled && it.nextAt == at && !it.isSkipping(now().ms()) }
        when {
            alarm == null -> null
            alarm.repeats -> alarm.copy(skippedAt = at).scheduled(now()).also { put(it) }
            else -> alarm.copy(enabled = false).planned().also { put(it) }
        }
    }

    /** Rings at the skipped time after all. */
    suspend fun unskip(id: Long): Alarm? = change(byUser = true) {
        store.get(id)?.takeIf { it.isSkipping(now().ms()) }?.copy(skippedAt = null)?.scheduled(now())?.also { put(it) }
    }

    suspend fun delete(id: Long) = change(byUser = true) {
        store.delete(id)
        scheduler.cancel(id)
    }

    suspend fun setEnabled(id: Long, enabled: Boolean): Alarm? = change(byUser = true) {
        store.get(id)?.copy(enabled = enabled)?.planned()?.also { put(it) }
    }

    /**
     * Android says that the time of alarm [id] has come. Does nothing if the alarm was changed in the
     * meantime, or has rung already.
     */
    suspend fun fire(id: Long) = change(byUser = false) {
        val alarm = store.get(id)
        // Android's alarm is used up. If it came much too early, it has to be set again.
        if (alarm != null && !ringIfDue(alarm, now())) scheduler.follow(alarm)
    }

    /** Rings again in [minutes]. Returns the alarm, or null if it was deleted while it rang. */
    suspend fun snooze(id: Long, minutes: Int): Alarm? = change(byUser = false) {
        val until = now().plusMinutes(minutes.toLong()).ms()
        store.get(id)?.copy(enabled = true, snoozedUntil = until)?.also { put(it) }
    }

    /** Ends a snooze: the alarm rings at its next ordinary time, or was for once and is done. */
    suspend fun cancelSnooze(id: Long): Alarm? = change(byUser = false) {
        store.get(id)?.takeIf { it.snoozed }?.done(now())?.also { put(it) }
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
    }

    /** False when [alarm] is not due yet. */
    private suspend fun ringIfDue(alarm: Alarm, now: ZonedDateTime): Boolean {
        val at = alarm.ringsAt
        val late = now.ms() - (at ?: return false)
        if (!alarm.enabled || late < -EARLY_MS) return false
        // Before the noise: if anything fails after this, the next one is safe. Counted from the time it was
        // due, or one that came a moment early would ring twice.
        put(alarm.done(if (late < 0) Instant.ofEpochMilli(at).atZone(now.zone) else now))
        if (late <= RING_LATE_MS) events.ring(alarm) else events.missed(alarm, at)
        return true
    }

    /** As it is after ringing: waiting for its next day, or off. */
    private fun Alarm.done(now: ZonedDateTime): Alarm =
        if (repeats) copy(snoozedUntil = null).scheduled(now) else copy(enabled = false).planned()

    /** As it is when the user has just set it. */
    private fun Alarm.planned(skipped: Long? = null): Alarm {
        val clean = copy(nextAt = null, snoozedUntil = null, skippedAt = skipped)
        return if (enabled) clean.scheduled(now()) else clean.copy(skippedAt = null)
    }

    /** With the times that follow [now], without the first of them while that is skipped. */
    private fun Alarm.scheduled(now: ZonedDateTime): Alarm {
        val first = nextOccurrence(now)
        if (!repeats || !isSkipping(now.ms())) return copy(nextAt = first, skippedAt = null)
        return copy(nextAt = nextOccurrence(Instant.ofEpochMilli(first).atZone(now.zone)), skippedAt = first)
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
    }
}
