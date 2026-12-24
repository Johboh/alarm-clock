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

    /** Something about the alarms changed, perhaps the next one. */
    fun changed()
}

/**
 * The alarms, and the only place that decides when they ring. Everything that changes them goes through
 * here, one at a time, and what is stored in [Alarm.nextAt] is always what Android was told.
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

    /** Adds or replaces [alarm]. A snooze it was in is over. Returns it with its id and the time it rings. */
    suspend fun save(alarm: Alarm): Alarm = change {
        val planned = alarm.planned()
        if (planned.id == 0L) {
            planned.copy(id = store.insert(planned)).also { scheduler.follow(it) }
        } else {
            planned.also { put(it) }
        }
    }

    suspend fun delete(id: Long) = change {
        store.delete(id)
        scheduler.cancel(id)
    }

    suspend fun setEnabled(id: Long, enabled: Boolean): Alarm? = change {
        store.get(id)?.copy(enabled = enabled)?.planned()?.also { put(it) }
    }

    /**
     * Android says that the time of alarm [id] has come. Does nothing if the alarm was changed in the
     * meantime, or has rung already.
     */
    suspend fun fire(id: Long) = change {
        val alarm = store.get(id)
        // Android's alarm is used up. If it came much too early, it has to be set again.
        if (alarm != null && !ringIfDue(alarm, now())) scheduler.follow(alarm)
    }

    /** Rings again in [minutes]. Returns the alarm, or null if it was deleted while it rang. */
    suspend fun snooze(id: Long, minutes: Int): Alarm? = change {
        val until = now().plusMinutes(minutes.toLong()).toInstant().toEpochMilli()
        store.get(id)?.copy(enabled = true, nextAt = until, snoozed = true)?.also { put(it) }
    }

    /** Ends a snooze: the alarm rings at its next ordinary time, or was for once and is done. */
    suspend fun cancelSnooze(id: Long): Alarm? = change {
        store.get(id)?.takeIf { it.snoozed }?.done(now())?.also { put(it) }
    }

    /**
     * Tells Android about every alarm again: it forgets them at a restart, and a new time zone or clock
     * moves them. Rings those that came due in the meantime, or reports them as missed.
     */
    suspend fun reschedule() = change {
        val now = now()
        for (alarm in store.all().filter { it.enabled }) {
            if (ringIfDue(alarm, now)) continue
            // The end of a snooze is a moment, not a time of day.
            put(if (alarm.snoozed) alarm else alarm.copy(nextAt = alarm.nextOccurrence(now)))
        }
    }

    /** False when [alarm] is not due yet. */
    private suspend fun ringIfDue(alarm: Alarm, now: ZonedDateTime): Boolean {
        val at = alarm.nextAt
        val late = now.toInstant().toEpochMilli() - (at ?: return false)
        if (!alarm.enabled || late < -EARLY_MS) return false
        // Before the noise: if anything fails after this, the next one is safe. Counted from the time it was
        // due, or one that came a moment early would ring twice.
        put(alarm.done(if (late < 0) Instant.ofEpochMilli(at).atZone(now.zone) else now))
        if (late <= RING_LATE_MS) events.ring(alarm) else events.missed(alarm, at)
        return true
    }

    /** As it is after ringing: waiting for its next day, or off. */
    private fun Alarm.done(now: ZonedDateTime): Alarm =
        if (days == Days.ONCE) copy(enabled = false, nextAt = null, snoozed = false) else copy(nextAt = nextOccurrence(now), snoozed = false)

    private fun Alarm.planned(): Alarm = copy(nextAt = if (enabled) nextOccurrence(now()) else null, snoozed = false)

    private suspend fun put(alarm: Alarm) {
        store.update(alarm)
        scheduler.follow(alarm)
    }

    private fun AlarmScheduler.follow(alarm: Alarm) {
        val at = alarm.nextAt
        if (at == null) cancel(alarm.id) else set(alarm.id, at)
    }

    private suspend fun <T> change(block: suspend () -> T): T = mutex.withLock { block() }.also { events.changed() }

    companion object {
        /** Later than this it is no use to ring: the alarm is reported as missed instead. */
        const val RING_LATE_MS = 30 * 60 * 1000L

        /** Android's clocks don't agree to the millisecond. */
        const val EARLY_MS = 2_000L
    }
}
