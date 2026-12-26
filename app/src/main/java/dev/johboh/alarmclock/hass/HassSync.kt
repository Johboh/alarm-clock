package dev.johboh.alarmclock.hass

import android.content.Context
import android.os.UserManager
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.container
import dev.johboh.alarmclock.log.Logger
import dev.johboh.alarmclock.log.logDuration
import dev.johboh.alarmclock.log.logTime
import dev.johboh.alarmclock.other.OtherAlarm
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

/** Keeps every helper in Home Assistant at the time of the first of its alarms. */
class HassSync(
    private val alarms: suspend () -> List<Alarm>,
    private val store: HassStore,
    private val client: HassClient,
    private val log: Logger = Logger.NONE,
    private val now: () -> Long = System::currentTimeMillis,
    /** The alarms of other apps that Home Assistant is to know about. */
    private val others: () -> List<OtherAlarm> = { emptyList() },
    /** What the phone is connected with, for the log. */
    private val connection: () -> String = { "" },
    /** Something to add to a failure to connect, such as a missing permission. */
    private val hint: (HassConfig) -> String? = { null },
) {
    /** One at a time, or an old time could arrive after a new one. */
    private val mutex = Mutex()

    /** What came of the last try for each helper, see [FRESH_MS]. */
    private val tries = mutableMapOf<String, Try>()

    private class Try(val config: HassConfig, val time: Long, val at: Long, val result: HassResult)

    /**
     * Sends the times that Home Assistant doesn't have yet, and looks if it still has the others: somebody can
     * have changed them there, and some helpers start with a time of their own. With [test] it sends all of them,
     * and that of the helper in the settings even if no alarm uses it. Returns the worst failure, if any.
     */
    suspend fun sync(test: Boolean = false): HassResult = mutex.withLock {
        val config = store.config.value
        if (!config.complete) return HassResult.Ok
        // A helper that has no time any more, and that no alarm uses, is of no interest.
        val known = store.status.value.filterValues { it.sent != null && it.sent != NO_ALARM }.keys
        val alarms = alarms()
        val others = others()
        val used = alarms.mapNotNull { it.publishedTo(config) }.toSet() + if (others.isEmpty()) emptySet() else setOf(config.entityId)
        val times = timesToPublish(alarms, config, if (test) known + config.entityId else known, others)
        // Forgets the errors of helpers that are gone.
        store.setStatus(store.status.value.filterKeys { it in times })

        var failure: HassResult.Failed? = null
        for ((entity, time) in times) {
            // Several things can ask for this at the same moment.
            val fresh = tries[entity]?.takeIf { !test && it.config == config && it.time == time && now() - it.at in 0..FRESH_MS }
            val result = when {
                fresh != null -> fresh.result
                !test && store.status.value[entity]?.sent == time -> check(config, entity, time)
                else -> send(config, entity, time, entity in used)
            }
            if (fresh == null) tries[entity] = Try(config, time, now(), result)
            // The settings were changed in the meantime: this says nothing about the new ones.
            if (store.config.value != config) return result
            if (result is HassResult.Failed && result.weight > (failure?.weight ?: -1)) failure = result
        }
        failure ?: HassResult.Ok
    }

    /** One that can work by itself later is worth more than one that can't: it is what decides on another try. */
    private val HassResult.Failed.weight get() = (if (retry) 2 else 0) + (if (pending) 1 else 0)

    private suspend fun send(config: HassConfig, entity: String, time: Long, used: Boolean): HassResult {
        val start = now()
        val result = client.send(config, entity, time).explained(config)
        if (store.config.value != config) return result
        val before = store.status.value[entity] ?: HassStatus()
        store.setStatus(
            when {
                result !is HassResult.Failed -> store.status.value + (entity to HassStatus(time, now()))
                // Such as a helper that was deleted there too: nothing to put right.
                !used && !result.retry -> store.status.value - entity
                else -> store.status.value + (entity to before.copy(error = result.message))
            },
        )
        if (result is HassResult.Failed) {
            log.error("$entity: could not be set to ${timeText(time)}. ${result.message}${if (result.retry) ". Tries again" else ""} ${took(start)}")
        } else {
            log.info("$entity: set to ${timeText(time)} ${took(start)}")
        }
        return result
    }

    /** Looks if [entity] still has [time], and sends it again if not. */
    private suspend fun check(config: HassConfig, entity: String, time: Long): HassResult {
        val start = now()
        val (has, answer) = client.read(config, entity)
        val result = answer.explained(config)
        if (store.config.value != config) return result
        if (result is HassResult.Failed) {
            store.setStatus(store.status.value + (entity to (store.status.value[entity] ?: HassStatus()).copy(error = result.message)))
            log.warn("$entity: could not be checked. ${result.message} ${took(start)}")
            return result.copy(pending = false)
        }
        store.setStatus(store.status.value + (entity to HassStatus(has, now())))
        if (has == time) {
            log.info("$entity: has ${timeText(time)}, as it should ${took(start)}")
            return HassResult.Ok
        }
        log.warn("$entity: had ${timeText(has)}, which this app didn't set")
        return send(config, entity, time, used = true)
    }

    private fun HassResult.explained(config: HassConfig): HassResult =
        if (this is HassResult.Failed && retry) copy(message = message + (hint(config)?.let { ". $it" } ?: "")) else this

    private fun timeText(time: Long?): String = when (time) {
        null -> "nothing"
        NO_ALARM -> "no alarm"
        else -> logTime(time * 1000)
    }

    private fun took(start: Long): String = "(" + listOf(logDuration(now() - start), connection()).filter { it.isNotEmpty() }.joinToString() + ")"

    companion object {
        /**
         * How long the time of a ringing alarm stays in Home Assistant at least, however fast somebody snoozes or
         * dismisses it. If the clock there is some seconds behind, an automation at that time has yet to start.
         * What the user changes in the app in the meantime ends this, and is sent at once.
         */
        const val HOLD_MS = 10_000L

        /** For so long the answer of Home Assistant counts, whatever it was. */
        private const val FRESH_MS = 5_000L

        /** How long to wait before the next time can be sent, when an alarm started to ring at [rangAt]. */
        fun holdFor(rangAt: Long, now: Long): Long = (rangAt + HOLD_MS - now).takeIf { it in 0..HOLD_MS } ?: 0
    }
}

/** What came of the [times] of the alarms, and of the last skip. */
class HassSent(private val times: HassResult, private val skipped: HassResult) {
    /** Home Assistant doesn't have everything yet, and another try can help. */
    val waiting: Boolean
        get() = times is HassResult.Failed && times.retry && times.pending || skipped is HassResult.Failed && skipped.retry

    /** Home Assistant should have the times, but couldn't be asked. */
    val unchecked: Boolean
        get() = times is HassResult.Failed && times.retry && !times.pending
}

/** Runs [HassSync], [HassSkipped] and [HassSkip] in the background, again and again until Home Assistant has the time. */
class HassWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = applicationContext.container
        container.others.look()
        val sent = container.sendToHass()
        container.hassSkip.check()
        container.log.flush()
        // Away from home there is no hurry if Home Assistant has the time: a few tries, in case the network was just not ready.
        return if (sent.waiting || sent.unchecked && runAttemptCount < 3) Result.retry() else Result.success()
    }

    companion object {
        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /** After every change of the alarms. */
        fun start(context: Context) {
            // WorkManager's own data is locked until the phone is unlocked; SystemReceiver comes back then.
            if (!context.getSystemService(UserManager::class.java).isUserUnlocked) return
            val container = context.container
            if (!container.hassSettings.config.value.complete) return
            val wait = HassSync.holdFor(container.settings.lastRangAt, System.currentTimeMillis())
            val work = WorkManager.getInstance(context)
            work.enqueueUniqueWork(
                "hass",
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<HassWorker>()
                    .setConstraints(online)
                    .setInitialDelay(wait, TimeUnit.MILLISECONDS)
                    // 30 s, 60 s, 90 s, ... : away from home for ten hours, it still tries twice an hour. HassNetwork helps out.
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
                    .build(),
            )
            // In case something is missed, or changed in Home Assistant.
            work.enqueueUniquePeriodicWork(
                "hass-check",
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<HassWorker>(6, TimeUnit.HOURS).setConstraints(online).build(),
            )
        }
    }
}
