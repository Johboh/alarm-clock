package dev.johboh.alarmclock.other

import android.app.ActivityOptions
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import android.provider.Settings
import androidx.core.content.edit
import kotlinx.serialization.json.Json

/** What Android tells about other apps and their alarms. Which of them it names is decided under "queries" in the manifest. */
class OtherApps(private val context: Context) {
    private val alarmManager = context.getSystemService(AlarmManager::class.java)
    private val packages = context.packageManager

    fun nextAlarm(): NextAlarm? =
        alarmManager.nextAlarmClock?.let { NextAlarm(it.showIntent?.creatorPackage ?: OtherAlarm.UNNAMED, it.triggerTime) }

    /** How often the phone was started. */
    fun bootCount(): Int = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)

    fun name(app: String): String {
        if (app == OtherAlarm.UNNAMED) return "Another app"
        return try {
            packages.getApplicationLabel(packages.getApplicationInfo(app, 0)).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            app
        }
    }

    fun isInstalled(app: String): Boolean = try {
        packages.getApplicationInfo(app, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    fun icon(app: String): Drawable? = try {
        packages.getApplicationIcon(app)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /** Opens the [alarm] of [app] there, or else that app. False if neither can be done. */
    fun open(app: String, alarm: OtherAlarm?): Boolean = (alarm != null && show(alarm)) || start(app)

    /** With what the app gave Android for this, if the alarm is still the next one. */
    private fun show(alarm: OtherAlarm): Boolean {
        val show = alarmManager.nextAlarmClock?.takeIf { it.triggerTime == alarm.at }?.showIntent ?: return false
        // Before Android 12 there is no telling whether anything would be seen.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !show.isActivity) return false
        val options = ActivityOptions.makeBasic()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION") // What replaces it is only in newer versions.
            options.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
        }
        return try {
            show.send(context, 0, null, null, null, null, options.toBundle())
            true
        } catch (_: PendingIntent.CanceledException) {
            false
        }
    }

    private fun start(app: String): Boolean {
        val launch = packages.getLaunchIntentForPackage(app) ?: return false
        return try {
            context.startActivity(launch)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }
}

/** In a file of its own, which isn't part of a backup: on another phone there are other alarms. */
class OtherPrefs(context: Context) : OtherStore {
    private val prefs = context.getSharedPreferences("other_alarms", Context.MODE_PRIVATE)

    override var state: OtherState =
        prefs.getString("state", null)?.let { runCatching { Json.decodeFromString<OtherState>(it) }.getOrNull() } ?: OtherState()
        set(value) {
            field = value
            prefs.edit { putString("state", Json.encodeToString(value)) }
        }
}
