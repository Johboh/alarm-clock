package dev.johboh.alarmclock.log

import android.util.Log
import dev.johboh.alarmclock.describe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Takes the lines of one part of the app. Never waits and never fails: an alarm rings whatever becomes of its line. */
fun interface Logger {
    /** [time] is when it happened. */
    fun write(level: LogLevel, message: String, time: Long)

    fun info(message: String) = write(LogLevel.INFO, message, System.currentTimeMillis())
    fun warn(message: String) = write(LogLevel.WARN, message, System.currentTimeMillis())
    fun error(message: String) = write(LogLevel.ERROR, message, System.currentTimeMillis())

    companion object {
        val NONE = Logger { _, _, _ -> }
    }
}

/**
 * What happened to the alarms, what was said to and by Home Assistant, and what Android did to the app. To find out
 * afterwards why an alarm was missed, or a sensor wrong. Shown in the app, and copied to Logcat.
 */
class EventLog(private val dao: LogDao, scope: CoroutineScope) {
    private val queue = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    val alarms = logger(LogCategory.ALARM)
    val hass = logger(LogCategory.HASS)
    val app = logger(LogCategory.APP)

    init {
        // One after the other, so that they stay in order.
        scope.launch {
            for (job in queue) {
                try {
                    job()
                } catch (e: Exception) {
                    Log.e(TAG, "Could not write the log", e)
                }
            }
        }
        queue.trySend { dao.deleteOlderThan(System.currentTimeMillis() - KEEP_DAYS * 24 * 60 * 60 * 1000L) }
    }

    fun observe(categories: Collection<LogCategory>, levels: Collection<LogLevel>): Flow<List<LogEvent>> =
        dao.observe(categories.toList(), levels.toList(), limit = 2_000)

    /** Waits until what was written so far is kept. For when Android may end the app right after. */
    suspend fun flush() {
        val done = CompletableDeferred<Unit>()
        queue.trySend { done.complete(Unit) }
        withTimeoutOrNull(2_000) { done.await() }
    }

    private fun logger(category: LogCategory) = Logger { level, message, time ->
        val priority = when (level) {
            LogLevel.INFO -> Log.INFO
            LogLevel.WARN -> Log.WARN
            LogLevel.ERROR -> Log.ERROR
        }
        Log.println(priority, TAG, message)
        queue.trySend { dao.insert(LogEvent(time = time, level = level, category = category, message = message)) }
    }

    companion object {
        const val KEEP_DAYS = 14
        private const val TAG = "AlarmClock"
    }
}

/** For the text of a line: "Mon 28 Dec 06:45". Never "tomorrow", which it isn't any more when the line is read. */
fun logTime(at: Long, zone: ZoneId = ZoneId.systemDefault()): String = Instant.ofEpochMilli(at).atZone(zone).format(minutes)

/** To the second: "Mon 28 Dec 06:45:00". */
fun logTimeExact(at: Long, zone: ZoneId = ZoneId.systemDefault()): String = Instant.ofEpochMilli(at).atZone(zone).format(seconds)

/** How long something took, or came late: "120 ms", "2.5 s", "4 min", "3 h 20 min". */
fun logDuration(ms: Long): String = when {
    ms < 1_000 -> "$ms ms"
    ms < 60_000 -> String.format(Locale.ENGLISH, "%.1f s", ms / 1000.0)
    ms < 60 * 60_000 -> "${ms / 60_000} min"
    else -> "${ms / (60 * 60_000)} h" + (ms / 60_000 % 60).let { if (it == 0L) "" else " $it min" }
}

private val minutes = DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.ENGLISH)
private val seconds = DateTimeFormatter.ofPattern("EEE d MMM HH:mm:ss", Locale.ENGLISH)

/** For a message about something that went wrong. */
fun Logger.error(what: String, e: Throwable) = error("$what: ${e.describe()}")
