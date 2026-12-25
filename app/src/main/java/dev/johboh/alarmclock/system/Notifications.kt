package dev.johboh.alarmclock.system

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dev.johboh.alarmclock.R
import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.alarm.AlarmReceiver
import dev.johboh.alarmclock.ring.RingActivity
import dev.johboh.alarmclock.ring.RingService
import dev.johboh.alarmclock.ui.MainActivity
import dev.johboh.alarmclock.ui.formatDayAndTime
import dev.johboh.alarmclock.ui.formatTime
import dev.johboh.alarmclock.ui.repeatText

class Notifications(private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)

    fun createChannels() {
        val ringing = NotificationChannel(CHANNEL_RINGING, "Ringing alarms", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Shows the alarm that is ringing, with buttons to snooze or dismiss it"
            // The app plays the alarm's own sound.
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val snoozed = NotificationChannel(CHANNEL_SNOOZED, "Snoozed alarms", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shows when a snoozed alarm will ring again"
        }
        val upcoming = NotificationChannel(CHANNEL_UPCOMING, "Upcoming alarm", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shows your next alarm during the last hour before it rings, with a button to skip it"
        }
        // One of its own, so that it can be turned off in Android's settings.
        val skipped = NotificationChannel(CHANNEL_SKIPPED, "Alarms skipped by Home Assistant", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Tells you when Home Assistant has skipped an alarm. You can also see this in the app's log"
        }
        val missed = NotificationChannel(CHANNEL_MISSED, "Missed alarms", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Tells you about alarms that nobody answered, or that could not ring because the phone was off"
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(ringing, snoozed, upcoming, skipped, missed))
    }

    /**
     * The ringing service's notification. Opens the whole screen when the screen is off, and on a locked phone if
     * [onLockScreen]. If not, its buttons are there.
     */
    fun ringing(alarm: Alarm, onLockScreen: Boolean): Notification {
        val wholeScreen = onLockScreen || !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val screen = PendingIntent.getActivity(
            context,
            0,
            Intent(context, RingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, CHANNEL_RINGING)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle(alarm.label.ifBlank { "Alarm" })
            .setContentText(formatTime(context, alarm.ringsAt ?: System.currentTimeMillis()))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(screen)
            .apply { if (wholeScreen) setFullScreenIntent(screen, true) }
            .addAction(0, "Snooze", serviceIntent(RingService.ACTION_SNOOZE))
            .addAction(0, "Dismiss", serviceIntent(RingService.ACTION_DISMISS))
            .build()
    }

    fun showSnoozed(alarm: Alarm) = show(
        ID_SNOOZED + alarm.id.toInt(),
        CHANNEL_SNOOZED,
        title = "Snoozed until ${formatTime(context, alarm.snoozedUntil ?: 0)}",
        text = alarm.label.ifBlank { "Alarm" },
    ) {
        setOngoing(true)
        setOnlyAlertOnce(true)
        addAction(0, "Dismiss", receiverIntent(AlarmReceiver.ACTION_CANCEL_SNOOZE, alarm))
    }

    fun clearSnoozed(id: Long) = manager.cancel(ID_SNOOZED + id.toInt())

    /** Null: there is none within the hour. Shown again for the same alarm it stays as it is. */
    fun showUpcoming(alarm: Alarm?) {
        val at = alarm?.nextAt ?: return manager.cancel(ID_UPCOMING)
        show(
            ID_UPCOMING,
            CHANNEL_UPCOMING,
            title = "Alarm at ${formatTime(context, at)}",
            text = alarm.label.ifBlank { if (alarm.repeats) repeatText(alarm.days) else "Once" },
        ) {
            setOnlyAlertOnce(true)
            setAutoCancel(false)
            setWhen(at)
            setTimeoutAfter((at - System.currentTimeMillis()).coerceAtLeast(1))
            addAction(0, "Skip this time", receiverIntent(AlarmReceiver.ACTION_SKIP, alarm))
        }
    }

    /** It rang nobody out of bed: tells why. [at] is when it would have rung. */
    fun showSkippedByHass(alarm: Alarm, at: Long) = show(
        ID_SKIPPED + alarm.id.toInt(),
        CHANNEL_SKIPPED,
        title = "Alarm skipped: ${formatDayAndTime(context, at)}" + if (alarm.label.isBlank()) "" else ", ${alarm.label}",
        text = "Home Assistant asked the app to skip this alarm.",
    )

    fun showSnoozeEndedByHass(alarm: Alarm) = show(
        ID_SKIPPED + alarm.id.toInt(),
        CHANNEL_SKIPPED,
        title = "Alarm dismissed: ${alarm.name()}",
        text = "It was snoozed until ${formatTime(context, alarm.snoozedUntil ?: 0)}, but Home Assistant asked the app to skip that.",
    )

    /** Whether the user lets [showSkippedByHass] show something. */
    fun showsSkipped(): Boolean = manager.areNotificationsEnabled() &&
        manager.getNotificationChannel(CHANNEL_SKIPPED)?.importance != NotificationManager.IMPORTANCE_NONE

    /** Android's page to turn that on or off, and to choose if it makes a sound. */
    fun skippedSettings(): Intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL_SKIPPED)

    fun showUnanswered(alarm: Alarm, minutes: Int) = show(
        ID_MISSED + alarm.id.toInt(),
        CHANNEL_MISSED,
        title = "Missed alarm: ${alarm.name()}",
        text = "It rang for ${if (minutes == 1) "1 minute" else "$minutes minutes"}, but nobody answered.",
    )

    fun showMissed(alarm: Alarm, at: Long) = show(
        ID_MISSED + alarm.id.toInt(),
        CHANNEL_MISSED,
        title = "Missed alarm: ${alarm.name()}",
        text = "It should have rung ${formatDayAndTime(context, at)}, but the phone was off or its clock was changed.",
    )

    /** Android didn't let the ringing start. */
    fun showCouldNotRing(alarm: Alarm, error: String) = show(
        ID_MISSED + alarm.id.toInt(),
        CHANNEL_RINGING,
        title = "Alarm: ${alarm.name()}",
        text = "The alarm could not ring: $error",
    )

    private fun Alarm.name() = label.ifBlank { formatTime(context, hour, minute) }

    @SuppressLint("MissingPermission") // Checked by areNotificationsEnabled().
    private fun show(id: Int, channel: String, title: String, text: String, more: NotificationCompat.Builder.() -> Unit = {}) {
        if (!manager.areNotificationsEnabled()) return
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setContentIntent(PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .apply(more)
            .build()
        manager.notify(id, notification)
    }

    private fun receiverIntent(action: String, alarm: Alarm) = PendingIntent.getBroadcast(
        context,
        alarm.id.toInt(),
        AlarmReceiver.intent(context, action, alarm.id, alarm.nextAt ?: 0),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun serviceIntent(action: String) =
        PendingIntent.getService(context, 0, RingService.intent(context, action), PendingIntent.FLAG_IMMUTABLE)

    companion object {
        const val ID_RINGING = 1
        private const val ID_UPCOMING = 2
        private const val CHANNEL_RINGING = "ringing"
        private const val CHANNEL_SNOOZED = "snoozed"
        private const val CHANNEL_UPCOMING = "upcoming"
        private const val CHANNEL_SKIPPED = "skipped"
        private const val CHANNEL_MISSED = "missed"
        private const val ID_SNOOZED = 100_000
        private const val ID_MISSED = 200_000
        private const val ID_SKIPPED = 300_000
    }
}
