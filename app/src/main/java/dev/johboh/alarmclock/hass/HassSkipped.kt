package dev.johboh.alarmclock.hass

import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.log.LogLevel
import dev.johboh.alarmclock.log.Logger
import dev.johboh.alarmclock.log.logTime
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What Home Assistant is told about the last skip: its [time] in epoch seconds, or [NO_ALARM] after it was undone. */
data class SkipReport(val time: Long, val sent: Boolean = false)

/**
 * Tells Home Assistant which alarm was skipped last, in a date and time helper of its own. The sensor of the next
 * alarm has the one after it by then, and Home Assistant decides what a skip means: lights without a sound, or
 * nothing at all. It is only told once, so an automation there can clear the helper.
 */
class HassSkipped(
    private val alarms: suspend () -> List<Alarm>,
    /** Not asked before there is something to send: an alarm can be skipped before the phone is unlocked. */
    private val config: () -> HassConfig,
    private val client: HassClient,
    /** Kept when the app ends, for when Home Assistant can't be reached now. */
    private val report: () -> SkipReport?,
    private val setReport: (SkipReport?) -> Unit,
    private val log: Logger = Logger.NONE,
) {
    /** One at a time, or an old skip could arrive after a new one. */
    private val mutex = Mutex()
    private var lastLine: String? = null

    /** [alarm] will not ring at [at], in epoch milliseconds. [send] tells it. */
    @Synchronized
    fun skipped(alarm: Alarm, at: Long) {
        if (alarm.publish) setReport(SkipReport(at / 1000))
    }

    /** [alarm] rings at [at] after all. Of interest if that is what Home Assistant was told last. */
    @Synchronized
    fun unskipped(alarm: Alarm, at: Long) {
        if (alarm.publish && report()?.time?.div(60) == at / 60_000) setReport(SkipReport(NO_ALARM))
    }

    /** The end of [done], unless there was another skip while it was sent. */
    @Synchronized
    private fun finish(done: SkipReport, result: SkipReport?) {
        if (report() == done) setReport(result)
    }

    /** Sends the last skip, if Home Assistant doesn't know it yet. With [test] it also looks if the helper is there. */
    suspend fun send(test: Boolean = false): HassResult = mutex.withLock {
        val waiting = report()?.takeIf { !it.sent }
        if (waiting == null && !test) return HassResult.Ok
        val config = config()
        val entity = config.skippedEntityId
        if (!config.complete || entity.isEmpty()) {
            // Not wanted, and too late once it is.
            waiting?.let { finish(it, null) }
            return HassResult.Ok
        }
        if (entity == config.skipEntityId || entity in config.nextEntities(alarms())) {
            val message = "$entity is already used for something else. Choose another sensor for the skipped alarm"
            line(LogLevel.ERROR, message)
            return HassResult.Failed(message, retry = false)
        }
        if (waiting == null) return client.readOptional(config, entity).result

        val result = client.sendOptional(config, entity, waiting.time)
        val time = if (waiting.time == NO_ALARM) "no alarm, as the skip was undone" else "${logTime(waiting.time * 1000)}, which is skipped"
        when (result) {
            HassResult.Ok -> {
                finish(waiting, waiting.copy(sent = true))
                lastLine = null
                log.info("$entity: set to $time")
            }
            HassResult.Missing -> {
                finish(waiting, null)
                line(LogLevel.INFO, "$entity: Home Assistant doesn't have it, so it isn't told what is skipped")
            }
            is HassResult.Failed -> line(LogLevel.ERROR, "$entity: could not be set to $time. ${result.message}${if (result.retry) ". The app will try again" else ""}")
        }
        result
    }

    /** Without the same line again and again. */
    private fun line(level: LogLevel, message: String) {
        if (message != lastLine) log.write(level, message, System.currentTimeMillis())
        lastLine = message
    }
}
