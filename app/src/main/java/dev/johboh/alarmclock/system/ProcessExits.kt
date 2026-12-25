package dev.johboh.alarmclock.system

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import dev.johboh.alarmclock.log.LogLevel
import dev.johboh.alarmclock.log.Logger

/**
 * Logs why the app ended before, at the time it did: a forced stop, a crash, or Android pausing it. That is why
 * alarms don't ring. Runs whenever the app starts.
 */
object ProcessExits {
    fun logNew(context: Context, settings: AppSettings, log: Logger) {
        val exits = context.getSystemService(ActivityManager::class.java)
            .getHistoricalProcessExitReasons(null, 0, 20)
            .filter { it.timestamp > settings.lastExitSeen }
            .sortedBy { it.timestamp }
        for (exit in exits) {
            val (level, reason) = describe(exit) ?: continue
            log.write(level, "The app ended: $reason" + (exit.description?.let { " ($it)" } ?: ""), exit.timestamp)
        }
        exits.lastOrNull()?.let { settings.lastExitSeen = it.timestamp }
    }

    /** Null for what is of no interest: Android ends apps that do nothing all the time, and its alarms start them again. */
    private fun describe(exit: ApplicationExitInfo): Pair<LogLevel, String>? = when (exit.reason) {
        ApplicationExitInfo.REASON_USER_REQUESTED ->
            LogLevel.WARN to "it was force-stopped, by you, by an update, or by Android because it wasn't used. Its alarms are gone until it is opened"
        ApplicationExitInfo.REASON_USER_STOPPED -> LogLevel.WARN to "the user of the phone was stopped"
        ApplicationExitInfo.REASON_CRASH -> LogLevel.ERROR to "it crashed"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> LogLevel.ERROR to "it crashed (native)"
        ApplicationExitInfo.REASON_ANR -> LogLevel.ERROR to "it didn't respond"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> LogLevel.ERROR to "it could not start"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> LogLevel.WARN to "it used too much of the phone"
        ApplicationExitInfo.REASON_FREEZER -> LogLevel.WARN to "Android stopped it while it was frozen"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> LogLevel.INFO to "a permission was changed"
        else -> null
    }
}
