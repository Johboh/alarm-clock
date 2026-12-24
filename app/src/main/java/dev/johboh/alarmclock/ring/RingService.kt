package dev.johboh.alarmclock.ring

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.container
import dev.johboh.alarmclock.system.Notifications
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
import kotlinx.serialization.json.Json

/** Runs while an alarm rings: the sound, the vibration, and the notification that opens [RingActivity]. */
class RingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val player by lazy { AlarmPlayer(this, container.sounds, scope) }
    private var timeout: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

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
        val notification = container.notifications.ringing(alarm)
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
        _ringing.value = alarm
        player.start(alarm, settings.fadeIn)
        timeout?.cancel()
        timeout = scope.launch {
            delay(silenceAfter)
            container.notifications.showUnanswered(alarm, settings.silenceAfterMinutes)
            end(snooze = false)
        }
    }

    private fun end(snooze: Boolean) {
        val alarm = _ringing.value ?: return stopSelf()
        timeout?.cancel()
        player.stop()
        _ringing.value = null
        if (!snooze) return finish()
        scope.launch {
            try {
                container.alarms.snooze(alarm.id, container.settings.value.snoozeMinutes)?.let { container.notifications.showSnoozed(it) }
            } catch (e: Exception) {
                Log.e("AlarmClock", "Could not snooze", e)
            }
            // Another alarm can have started in the meantime.
            if (_ringing.value == null) finish()
        }
    }

    private fun finish() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        player.stop()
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
