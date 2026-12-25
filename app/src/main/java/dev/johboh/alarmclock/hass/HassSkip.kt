package dev.johboh.alarmclock.hass

import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.log.Logger
import dev.johboh.alarmclock.log.logTime
import dev.johboh.alarmclock.log.logTimeExact
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * How long before an alarm the button in Home Assistant counts for it. Less than a day, or pressing it because
 * somebody is up, just after the alarm of today, would skip that of tomorrow.
 */
const val SKIP_WINDOW_MS = 12 * 60 * 60 * 1000L

/** How long before an alarm the app asks if the button was pressed. The second time is for what the first one missed. */
val SKIP_CHECKS_MS = listOf(120_000L, 30_000L)

/** The next alarm that is for Home Assistant: the only one that it can skip, also when it is a snooze. */
private fun nextPublished(alarms: List<Alarm>, now: Long): Alarm? =
    alarms.filter { alarm -> alarm.enabled && alarm.publish && alarm.ringsAt.let { it != null && it > now } }.minByOrNull { it.ringsAt!! }

/**
 * The alarm that is to be skipped because the button was pressed at [press], or null. A press before [after] is of
 * no use any more: it did its work, or an alarm has rung or was changed since.
 */
fun skippedBy(press: Long, alarms: List<Alarm>, after: Long, now: Long): Alarm? =
    nextPublished(alarms, now)?.takeIf { press > after && press >= it.ringsAt!! - SKIP_WINDOW_MS }

/**
 * Lets Home Assistant skip the next alarm, with a button there. The app asks when it was pressed, some times before
 * an alarm, instead of keeping a connection that a sleeping phone would lose. Without an answer the alarm rings.
 */
class HassSkip(
    private val alarms: suspend () -> List<Alarm>,
    private val store: HassStore,
    private val client: HassClient,
    /** Up to when presses have been dealt with, see [skippedBy]. */
    private val doneUntil: () -> Long,
    private val setDoneUntil: (Long) -> Unit,
    private val skip: suspend (Alarm) -> Unit,
    private val log: Logger = Logger.NONE,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private var askedAt = 0L
    private var lastResult: HassResult = HassResult.Ok
    private var lastLine: String? = null

    /** With [test] it also asks when there is nothing to skip, to find out if the button is there. */
    suspend fun check(test: Boolean = false): HassResult = mutex.withLock {
        val config = store.config.value
        if (!config.complete || config.skipButton.isEmpty()) return HassResult.Ok
        val next = nextPublished(alarms(), now())
        if (!test && (next == null || next.ringsAt!! - now() > SKIP_WINDOW_MS)) return HassResult.Ok

        // Several things can ask for this at the same moment. Just before an alarm every try counts.
        val soon = next != null && next.ringsAt!! - now() <= SKIP_CHECKS_MS.max() + 60_000
        if (!test && now() - askedAt in 0..FRESH_MS && (lastResult == HassResult.Ok || !soon)) return lastResult

        val button = config.skipButton
        val (press, result) = client.pressed(config, button)
        askedAt = now()
        lastResult = result
        if (result is HassResult.Failed) {
            log.warn("$button: could not be asked. ${result.message}" + (next?.let { ". ${it.logName} rings unless it is asked in time" } ?: ""))
            return result
        }
        // With the alarms as they are now, after waiting for the answer.
        val skipped = press?.let { skippedBy(it, alarms(), doneUntil(), now()) }
        if (skipped != null) {
            log.info("$button: pressed ${logTimeExact(press)}. Skips ${skipped.logName}, ${logTime(skipped.ringsAt!!)}")
            // First, so that whatever happens it can't skip another one as well. The clocks may differ a little.
            setDoneUntil(maxOf(press, now()))
            skip(skipped)
        } else {
            val line = "$button: " + (if (press == null) "never pressed" else "last pressed ${logTimeExact(press)}, which doesn't count now")
            // The same answer is only of interest just before an alarm.
            if (soon || line != lastLine) log.info(line + if (soon) ". ${next.logName} rings" else "")
            lastLine = line
        }
        result
    }

    private companion object {
        /** For so long the answer of Home Assistant counts. */
        const val FRESH_MS = 5_000L
    }
}
