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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

/** Keeps every helper in Home Assistant at the time of the first of its alarms. */
class HassSync(
    private val alarms: suspend () -> List<Alarm>,
    private val store: HassStore,
    private val client: HassClient,
    private val now: () -> Long = System::currentTimeMillis,
    /** Something to add to a failure to connect, such as a missing permission. */
    private val hint: (HassConfig) -> String? = { null },
) {
    /** One at a time, or an old time could arrive after a new one. */
    private val mutex = Mutex()

    /**
     * Sends the times that Home Assistant doesn't have yet. With [test] it sends all of them, and that of the
     * helper in the settings even if no alarm uses it. Returns the first failure, if any.
     */
    suspend fun sync(test: Boolean = false): HassResult = mutex.withLock {
        val config = store.config.value
        if (!config.complete) return HassResult.Ok
        // A helper that has no time any more, and that no alarm uses, is of no interest.
        val known = store.status.value.filterValues { it.sent != null && it.sent != NO_ALARM }.keys
        val alarms = alarms()
        val used = alarms.mapNotNull { it.publishedTo(config) }.toSet()
        val times = timesToPublish(alarms, config, now(), if (test) known + config.entityId else known)
        // Forgets the errors of helpers that are gone.
        store.setStatus(store.status.value.filterKeys { it in times })

        var failure: HassResult.Failed? = null
        for ((entity, time) in times) {
            val before = store.status.value[entity] ?: HassStatus()
            if (!test && before.sent == time && before.error == null) continue
            val result = client.send(config, entity, time).let {
                if (it is HassResult.Failed && it.retry) it.copy(message = it.message + (hint(config)?.let { hint -> ". $hint" } ?: "")) else it
            }
            // The settings were changed in the meantime: this says nothing about the new ones.
            if (store.config.value != config) return result
            store.setStatus(
                when {
                    result !is HassResult.Failed -> store.status.value + (entity to HassStatus(time, now()))
                    // Such as a helper that was deleted there too: nothing to put right.
                    entity !in used && !result.retry -> store.status.value - entity
                    else -> store.status.value + (entity to before.copy(error = result.message))
                },
            )
            // One that can work by itself later is worth more than one that can't: it is what decides on another try.
            if (result is HassResult.Failed && (failure == null || result.retry && !failure.retry)) failure = result
        }
        failure ?: HassResult.Ok
    }

    companion object {
        /**
         * How long the time of a ringing alarm stays in Home Assistant. Automations compare it with the
         * clock, which they see once a minute: the next time must not replace it before they have looked.
         * What the user changes in the meantime ends this, and is sent at once.
         */
        const val HOLD_MS = 90_000L

        /** How long to wait before the next time can be sent, when an alarm started to ring at [rangAt]. */
        fun holdFor(rangAt: Long, now: Long): Long = (rangAt + HOLD_MS - now).takeIf { it in 0..HOLD_MS } ?: 0
    }
}

/** Runs [HassSkip] and [HassSync] in the background, again and again until Home Assistant has the time. */
class HassWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = applicationContext.container
        container.hassSkip.check()
        val result = container.hass.sync()
        return if (result is HassResult.Failed && result.retry) Result.retry() else Result.success()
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
                    // 30 s, 60 s, 90 s, ... : away from home for ten hours, it still tries twice an hour.
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
                    .build(),
            )
            // In case something is missed. Does nothing when Home Assistant has the time.
            work.enqueueUniquePeriodicWork(
                "hass-check",
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<HassWorker>(6, TimeUnit.HOURS).setConstraints(online).build(),
            )
        }
    }
}
