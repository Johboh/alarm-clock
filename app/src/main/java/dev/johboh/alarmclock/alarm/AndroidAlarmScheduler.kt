package dev.johboh.alarmclock.alarm

import android.app.AlarmManager
import android.app.AlarmManager.AlarmClockInfo
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import dev.johboh.alarmclock.log.Logger
import dev.johboh.alarmclock.ui.MainActivity

/** Alarms of the kind that wakes the phone at the exact time, and that Android shows as the next alarm. */
class AndroidAlarmScheduler(private val context: Context, private val log: Logger) : AlarmScheduler {
    private val manager = context.getSystemService(AlarmManager::class.java)

    override fun set(id: Long, at: Long) {
        val show = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        try {
            manager.setAlarmClock(AlarmClockInfo(at, show), fireIntent(id))
        } catch (e: SecurityException) {
            // Android 12: the user took the permission away. The app says so; this can be minutes late.
            log.error("Android doesn't let the app set exact alarms. This one can be late")
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, fireIntent(id))
        }
    }

    /** Has [AlarmReceiver.ACTION_CHECK] sent at [at], or never if that is null. Not an alarm for the user to see. */
    fun setCheck(at: Long?) {
        val intent = PendingIntent.getBroadcast(
            context,
            0,
            AlarmReceiver.intent(context, AlarmReceiver.ACTION_CHECK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        when {
            at == null -> manager.cancel(intent)
            canBeExact(context) -> manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
            else -> manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
        }
    }

    override fun cancel(id: Long) = manager.cancel(fireIntent(id))

    private fun fireIntent(id: Long) = PendingIntent.getBroadcast(
        context,
        id.toInt(),
        AlarmReceiver.intent(context, AlarmReceiver.ACTION_FIRE, id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        /** False only on Android 12, where the user can turn it off. */
        fun canBeExact(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S || context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    }
}
