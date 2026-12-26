package dev.johboh.alarmclock.alarm

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import dev.johboh.alarmclock.AppContainer
import dev.johboh.alarmclock.container
import dev.johboh.alarmclock.log.error
import kotlinx.coroutines.launch
import java.time.ZoneId

/** The time of an alarm has come, or that of a [ACTION_CHECK], a button of a notification was tapped, or the phone has another connection. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra(EXTRA_ID, 0)
        work(context) {
            when (intent.action) {
                ACTION_FIRE -> alarms.fire(id)
                ACTION_CANCEL_SNOOZE -> {
                    alarms.cancelSnooze(id)
                    notifications.clearSnoozed(id)
                }
                ACTION_SKIP -> alarms.skip(id, at = intent.getLongExtra(EXTRA_AT, 0))
                ACTION_CHECK -> check()
                ACTION_NETWORK -> networkChanged(intent.getIntExtra(EXTRA_TRANSPORT, 0))
            }
        }
    }

    companion object {
        const val ACTION_FIRE = "dev.johboh.alarmclock.FIRE"
        const val ACTION_CANCEL_SNOOZE = "dev.johboh.alarmclock.CANCEL_SNOOZE"
        const val ACTION_SKIP = "dev.johboh.alarmclock.SKIP"

        /** Nothing rings, but there is something to show or to send: see [nextCheck]. */
        const val ACTION_CHECK = "dev.johboh.alarmclock.CHECK"

        /** The phone has another connection, while something waits to be sent: see HassNetwork. */
        private const val ACTION_NETWORK = "dev.johboh.alarmclock.NETWORK"
        private const val EXTRA_TRANSPORT = "transport"
        private const val EXTRA_ID = "id"
        private const val EXTRA_AT = "at"

        fun intent(context: Context, action: String, id: Long = 0, at: Long = 0): Intent =
            Intent(context, AlarmReceiver::class.java).setAction(action).putExtra(EXTRA_ID, id).putExtra(EXTRA_AT, at)

        /** That there is a connection of the kind [transport], one of NetworkCapabilities. */
        fun networkIntent(context: Context, transport: Int): Intent =
            Intent(context, AlarmReceiver::class.java).setAction(ACTION_NETWORK).setIdentifier("$transport").putExtra(EXTRA_TRANSPORT, transport)
    }
}

/** A restart, an update of the app, or a new clock or time zone: sets the alarms again. */
class SystemReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // The receiver is open to other apps, but setting the alarms again does no harm.
        val why = when (intent.action) {
            Intent.ACTION_LOCKED_BOOT_COMPLETED -> "The phone has started"
            Intent.ACTION_BOOT_COMPLETED -> "The phone has started, and was unlocked"
            Intent.ACTION_MY_PACKAGE_REPLACED -> "The app was updated"
            Intent.ACTION_TIME_CHANGED -> "The clock of the phone was set"
            Intent.ACTION_TIMEZONE_CHANGED -> "The time zone is ${ZoneId.systemDefault()} now"
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> "Android lets the app set exact alarms again"
            else -> null
        }
        work(context) {
            why?.let(log.app::info)
            if (intent.action in RESTARTS) restarted() else reschedule()
        }
    }
}

/** Another alarm is the next one of the phone, from this app or any other. */
class NextAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED) work(context) { nextAlarmChanged() }
    }
}

private val RESTARTS = listOf(Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)

/** Runs [block] outside the main thread, with the phone kept awake until it is done. */
private fun BroadcastReceiver.work(context: Context, block: suspend AppContainer.() -> Unit) {
    // Longer than the receiver itself: the ringing service takes its own lock once it has started.
    context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AlarmClock:receiver")
        .apply { setReferenceCounted(false) }
        .acquire(20_000)
    val pending = goAsync()
    val container = context.container
    container.appScope.launch {
        try {
            container.block()
        } catch (e: Exception) {
            container.log.app.error("Failed at an alarm or a restart", e)
        } finally {
            container.log.flush()
            pending.finish()
        }
    }
}
