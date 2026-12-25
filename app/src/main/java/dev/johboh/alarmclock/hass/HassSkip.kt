package dev.johboh.alarmclock.hass

import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.alarm.isSkippedAt
import dev.johboh.alarmclock.alarm.isSnoozedUntil
import dev.johboh.alarmclock.alarm.occurrenceAt
import dev.johboh.alarmclock.log.LogLevel
import dev.johboh.alarmclock.log.Logger
import dev.johboh.alarmclock.log.logTime
import dev.johboh.alarmclock.log.logTimeExact
import dev.johboh.alarmclock.other.OtherAlarm
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZonedDateTime

/** How long before an alarm the app looks if it is to be skipped. The second time is for what the first one missed. */
val SKIP_CHECKS_MS = listOf(120_000L, 30_000L)

/** A helper that was never set has a time in the first days of 1970. */
private const val UNSET_SECONDS = 2 * 24 * 60 * 60L

/** What becomes of the time that Home Assistant asks to skip. */
sealed interface SkipDecision {
    /** There is no time to skip. */
    data object Unset : SkipDecision

    /** This very time was dealt with before. If the alarm rings now, that is because the user wants it to. */
    data object Handled : SkipDecision
    data object Past : SkipDecision

    /** No alarm rings then: it was moved, turned off or deleted. It never means another one instead. */
    data object NoMatch : SkipDecision
    data object SkippedAlready : SkipDecision

    /** Mostly one alarm, but several can ring at the same minute. The [snoozed] ones only lose their snooze. */
    data class Skip(val alarms: List<Alarm>, val snoozed: List<Alarm> = emptyList()) : SkipDecision
}

/**
 * What to do about [seconds], the time to skip in epoch seconds as Home Assistant has it, or null. [handled] is the
 * one that was dealt with last. Only for alarms that are sent to Home Assistant, and to the minute.
 */
fun skipDecision(seconds: Long?, handled: Long?, alarms: List<Alarm>, now: ZonedDateTime): SkipDecision {
    if (seconds == null || seconds < UNSET_SECONDS) return SkipDecision.Unset
    if (seconds == handled) return SkipDecision.Handled
    val at = seconds * 1000
    val matches = alarms.filter { it.publish && it.occurrenceAt(at, now) != null }
    val toSkip = matches.filterNot { it.isSkippedAt(at, now.zone) }
    val snoozed = alarms.filter { it.publish && it.isSnoozedUntil(at, now) }
    return when {
        toSkip.isNotEmpty() || snoozed.isNotEmpty() -> SkipDecision.Skip(toSkip, snoozed)
        matches.isNotEmpty() -> SkipDecision.SkippedAlready
        at <= now.toInstant().toEpochMilli() -> SkipDecision.Past
        else -> SkipDecision.NoMatch
    }
}

/**
 * Lets Home Assistant skip an alarm or end a snooze, by setting a date and time helper there to when it rings. The
 * app looks at it some times before an alarm, and whenever it is in contact anyway, instead of keeping a connection
 * that a sleeping phone would lose. Without an answer the alarm rings.
 */
class HassSkip(
    private val alarms: suspend () -> List<Alarm>,
    private val store: HassStore,
    private val client: HassClient,
    /** The last value of the helper that was dealt with, also before the app was started again. */
    private val handled: () -> Long?,
    private val setHandled: (Long) -> Unit,
    /** Skips an alarm at the given time, in epoch milliseconds. */
    private val skip: suspend (Alarm, Long) -> Unit,
    /** Ends the snooze of an alarm, which is no skip: the alarm has rung. */
    private val cancelSnooze: suspend (Alarm) -> Unit,
    private val log: Logger = Logger.NONE,
    private val now: () -> ZonedDateTime = ZonedDateTime::now,
    /** The alarms of other apps that Home Assistant knows about. They can't be skipped, but the log can say so. */
    private val others: () -> List<OtherAlarm> = { emptyList() },
) {
    private val mutex = Mutex()
    private var askedAt = 0L
    private var lastResult: HassResult = HassResult.Ok
    private var lastLine: String? = null

    /** With [test] it also looks when there is nothing to skip, to find out if the helper is there. */
    suspend fun check(test: Boolean = false): HassResult = mutex.withLock {
        val config = store.config.value
        val entity = config.skipEntityId
        if (!config.complete || entity.isEmpty()) return HassResult.Ok
        val published = alarms().filter { it.publish }
        if (entity in config.nextEntities(published)) {
            // It would skip every alarm that is sent.
            val message = "$entity is already used for the next alarm. Choose another sensor for skipping"
            line(LogLevel.ERROR, message, always = false)
            return HassResult.Failed(message, retry = false)
        }
        val next = published.filter { alarm -> alarm.enabled && alarm.ringsAt.let { it != null && it > nowMs() } }.minByOrNull { it.ringsAt!! }
        if (!test && next == null && others().isEmpty()) return HassResult.Ok

        // Several things can ask for this at the same moment. Just before an alarm every try counts.
        val soon = next != null && next.ringsAt!! - nowMs() <= SKIP_CHECKS_MS.max() + 60_000
        if (!test && nowMs() - askedAt in 0..FRESH_MS && (lastResult !is HassResult.Failed || !soon)) return lastResult

        val (seconds, result) = client.readOptional(config, entity)
        askedAt = nowMs()
        lastResult = result
        val rings = if (soon) ". ${next.logName} rings" else ""
        when (result) {
            is HassResult.Failed -> line(LogLevel.WARN, "$entity: could not be read. ${result.message}$rings", always = true)
            HassResult.Missing -> line(LogLevel.INFO, "$entity: Home Assistant doesn't have it, so it can't skip an alarm", always = false)
            HassResult.Ok -> decide(entity, seconds, rings)
        }
        result
    }

    private suspend fun decide(entity: String, seconds: Long?, rings: String) {
        val soon = rings.isNotEmpty()
        val now = now()
        val time = seconds?.let { logTimeExact(it * 1000, now.zone) }
        // With the alarms as they are now, after waiting for the answer.
        when (val decision = skipDecision(seconds, handled(), alarms(), now)) {
            SkipDecision.Unset -> line(LogLevel.INFO, "$entity: nothing to skip$rings", soon)
            SkipDecision.Handled -> line(LogLevel.INFO, "$entity: still has $time, which was handled before$rings", soon)
            SkipDecision.Past -> line(LogLevel.INFO, "$entity: has $time, which has passed$rings", soon)
            SkipDecision.NoMatch -> {
                val why = if (others().any { it.at / 60_000 == seconds!! / 60 }) "that is an alarm of another app, which only that app can skip" else "no alarm for Home Assistant rings then"
                line(LogLevel.WARN, "$entity: has $time, but $why. Nothing is skipped$rings", soon)
            }
            SkipDecision.SkippedAlready -> {
                line(LogLevel.INFO, "$entity: has $time, which is skipped already", always = true)
                setHandled(seconds!!)
            }
            is SkipDecision.Skip -> {
                for (alarm in decision.alarms) {
                    line(LogLevel.INFO, "$entity: has $time. Skips ${alarm.logName}, ${logTime(seconds!! * 1000, now.zone)}", always = true)
                    skip(alarm, seconds * 1000)
                }
                for (alarm in decision.snoozed) {
                    line(LogLevel.INFO, "$entity: has $time. Ends the snooze of ${alarm.logName}", always = true)
                    cancelSnooze(alarm)
                }
                // Last: if the app ends before this, the alarm is found skipped the next time.
                setHandled(seconds!!)
            }
        }
    }

    /** The same line again and again is only of interest just before an alarm. */
    private fun line(level: LogLevel, message: String, always: Boolean) {
        if (always || message != lastLine) log.write(level, message, nowMs())
        lastLine = message
    }

    private fun nowMs(): Long = now().toInstant().toEpochMilli()

    private companion object {
        /** For so long the answer of Home Assistant counts. */
        const val FRESH_MS = 5_000L
    }
}
