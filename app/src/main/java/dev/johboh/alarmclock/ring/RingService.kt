package dev.johboh.alarmclock.ring

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.alarm.SoundKind
import dev.johboh.alarmclock.container
import dev.johboh.alarmclock.log.error
import dev.johboh.alarmclock.log.logDuration
import dev.johboh.alarmclock.system.Notifications
import dev.johboh.alarmclock.system.SystemStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

/** Runs while an alarm rings: the sound, the vibration, and the notification that opens [RingActivity]. */
class RingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val player by lazy { AlarmPlayer(this, container.sounds, scope, log) }
    private val log by lazy { container.log.alarms }
    private var timeout: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var startedAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_RING -> ring(Json.decodeFromString(Alarm.serializer(), intent.getStringExtra(EXTRA_ALARM)!!))
            ACTION_SNOOZE -> end(snooze = true)
            ACTION_DISMISS -> end(snooze = false)
            else -> if (ringing.value == null) stopSelf()
        }
        // Killed while it rings: Android starts it again with the same alarm.
        return START_REDELIVER_INTENT
    }

    /** If another alarm is ringing, this one takes over: there is one noise, and one thing to dismiss. */
    private fun ring(alarm: Alarm) {
        val notification = container.notifications.ringing(alarm, container.settings.value.onLockScreen)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(Notifications.ID_RINGING, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        } else {
            startForeground(Notifications.ID_RINGING, notification)
        }
        container.notifications.clearSnoozed(alarm.id)
        val settings = container.settings.value
        val silenceAfter = settings.silenceAfterMinutes * 60_000L
        wakeLock?.release()
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AlarmClock:ringing")
            .apply {
                setReferenceCounted(false)
                acquire(silenceAfter + 60_000)
            }
        _ringing.value?.let { log.info("${it.logName}: another alarm takes over") }
        _ringing.value = alarm
        container.ringingStarted(alarm)
        startedAt = SystemClock.elapsedRealtime()
        player.start(alarm, settings)
        logStart(alarm)
        timeout?.cancel()
        timeout = scope.launch {
            delay(silenceAfter)
            container.notifications.showUnanswered(alarm, settings.silenceAfterMinutes)
            log.warn("${alarm.logName}: nobody answered")
            end(snooze = false, answered = false)
        }
    }

    private fun end(snooze: Boolean, answered: Boolean = true) {
        val alarm = _ringing.value ?: return stopSelf()
        timeout?.cancel()
        player.stop()
        _ringing.value = null
        if (!snooze) {
            log.info("${alarm.logName}: ended after ${rangFor()}")
            val told = container.appScope.launch { container.ringingEnded(alarm) }
            if (answered) return finish()
            // The phone may be asleep, and then only a running service can still reach Home Assistant.
            scope.launch {
                withTimeoutOrNull(TELL_MS) { told.join() }
                if (_ringing.value == null) finish()
            }
            return
        }
        scope.launch {
            try {
                container.alarms.snooze(alarm.id, container.settings.value.snoozeMinutes)?.let { container.notifications.showSnoozed(it) }
            } catch (e: Exception) {
                log.error("${alarm.logName}: could not snooze", e)
            }
            container.appScope.launch { container.ringingEnded(alarm) }
            // Another alarm can have started in the meantime.
            if (_ringing.value == null) finish()
        }
    }

    private fun logStart(alarm: Alarm) {
        val vibrates = alarm.vibrate ?: container.settings.value.vibrate
        val audio = getSystemService(AudioManager::class.java)
        val sound = when {
            alarm.sound.kind == SoundKind.SILENT -> "without a sound"
            else -> "at volume ${audio.getStreamVolume(AudioManager.STREAM_ALARM)} of ${audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)}"
        }
        log.info("${alarm.logName}: the ringing has started, $sound${if (vibrates) ", and vibrates" else ""}")
        val problems = SystemStatus.ringingProblems(this)
        if (problems.isNotEmpty()) log.warn("${alarm.logName}: may not be heard or seen: ${problems.joinToString()}")
    }

    private fun rangFor() = logDuration(SystemClock.elapsedRealtime() - startedAt)

    private fun finish() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        player.stop()
        _ringing.value?.let { alarm ->
            log.warn("${alarm.logName}: Android ended the ringing after ${rangFor()}")
            container.appScope.launch { container.ringingEnded(alarm) }
        }
        _ringing.value = null
        wakeLock?.release()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val ACTION_RING = "ring"
        const val ACTION_SNOOZE = "snooze"
        const val ACTION_DISMISS = "dismiss"
        private const val EXTRA_ALARM = "alarm"

        /** How long to wait for Home Assistant when nobody answered. */
        private const val TELL_MS = 15_000L

        private val _ringing = MutableStateFlow<Alarm?>(null)

        /** The alarm that is ringing now. */
        val ringing: StateFlow<Alarm?> = _ringing.asStateFlow()

        fun ring(context: Context, alarm: Alarm) {
            context.startForegroundService(
                Intent(context, RingService::class.java).setAction(ACTION_RING)
                    .putExtra(EXTRA_ALARM, Json.encodeToString(Alarm.serializer(), alarm)),
            )
        }

        /** [action] is [ACTION_SNOOZE] or [ACTION_DISMISS]. */
        fun intent(context: Context, action: String): Intent = Intent(context, RingService::class.java).setAction(action)
    }
}
