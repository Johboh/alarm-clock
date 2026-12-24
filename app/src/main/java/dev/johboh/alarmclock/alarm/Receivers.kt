package dev.johboh.alarmclock.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import dev.johboh.alarmclock.AppContainer
import dev.johboh.alarmclock.container
import kotlinx.coroutines.launch

/** The time of an alarm has come, or the user ended a snooze from its notification. */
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
            }
        }
    }

    companion object {
        const val ACTION_FIRE = "dev.johboh.alarmclock.FIRE"
        const val ACTION_CANCEL_SNOOZE = "dev.johboh.alarmclock.CANCEL_SNOOZE"
        private const val EXTRA_ID = "id"

        fun intent(context: Context, action: String, id: Long): Intent =
            Intent(context, AlarmReceiver::class.java).setAction(action).putExtra(EXTRA_ID, id)
    }
}

/** A restart, an update of the app, or a new clock or time zone: sets the alarms again. */
class SystemReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // The receiver is open to other apps, but setting the alarms again does no harm.
        work(context) { alarms.reschedule() }
    }
}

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
            Log.e("AlarmClock", "Receiver failed", e)
        } finally {
            pending.finish()
        }
    }
}
