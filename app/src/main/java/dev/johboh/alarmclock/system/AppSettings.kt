package dev.johboh.alarmclock.system

import android.content.Context
import androidx.core.content.edit
import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.hass.SkipReport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json

/** The settings that count for every alarm. */
data class RingSettings(
    val snoozeMinutes: Int = 10,
    /** An alarm nobody answers stops after this long. */
    val silenceAfterMinutes: Int = 10,
    /** Starts low and reaches full volume in half a minute. Off: full volume at once. */
    val fadeIn: Boolean = true,
    /** With headphones connected, alarms are heard from the phone too. Off: only in the headphones. */
    val alsoSpeaker: Boolean = true,
    /** For the alarms that don't have their own choice, see Alarm.vibrate. */
    val vibrate: Boolean = true,
    /** A ringing alarm fills the screen of a locked phone. Off: there is only the notification. */
    val onLockScreen: Boolean = true,
)

/** When the app is dark. The screen of a ringing alarm always is. */
enum class DarkMode { AS_PHONE, ON, OFF }

/** [context] is the device-protected one: ringing needs these before the phone is unlocked. */
class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _ring = MutableStateFlow(
        RingSettings().let {
            RingSettings(
                snoozeMinutes = prefs.getInt(KEY_SNOOZE, it.snoozeMinutes),
                silenceAfterMinutes = prefs.getInt(KEY_SILENCE, it.silenceAfterMinutes),
                fadeIn = prefs.getBoolean(KEY_FADE_IN, it.fadeIn),
                alsoSpeaker = prefs.getBoolean(KEY_ALSO_SPEAKER, it.alsoSpeaker),
                vibrate = prefs.getBoolean(KEY_VIBRATE, it.vibrate),
                onLockScreen = prefs.getBoolean(KEY_ON_LOCK_SCREEN, it.onLockScreen),
            )
        },
    )
    val ring: StateFlow<RingSettings> = _ring.asStateFlow()
    val value: RingSettings get() = _ring.value

    fun setRing(settings: RingSettings) {
        prefs.edit {
            putInt(KEY_SNOOZE, settings.snoozeMinutes)
            putInt(KEY_SILENCE, settings.silenceAfterMinutes)
            putBoolean(KEY_FADE_IN, settings.fadeIn)
            putBoolean(KEY_ALSO_SPEAKER, settings.alsoSpeaker)
            putBoolean(KEY_VIBRATE, settings.vibrate)
            putBoolean(KEY_ON_LOCK_SCREEN, settings.onLockScreen)
        }
        _ring.value = settings
    }

    private val _updateCheck = MutableStateFlow(prefs.getBoolean(KEY_UPDATE_CHECK, true))

    /** Look for a newer version when the app is opened. Off: only with the button. */
    val updateCheck: StateFlow<Boolean> = _updateCheck.asStateFlow()

    fun setUpdateCheck(on: Boolean) {
        prefs.edit { putBoolean(KEY_UPDATE_CHECK, on) }
        _updateCheck.value = on
    }

    private val _betas = MutableStateFlow(prefs.getBoolean(KEY_BETAS, false))

    /** Get betas too. Off: only the released versions. */
    val betas: StateFlow<Boolean> = _betas.asStateFlow()

    fun setBetas(on: Boolean) {
        prefs.edit { putBoolean(KEY_BETAS, on) }
        _betas.value = on
    }

    private val _otherApps = MutableStateFlow(prefs.getStringSet(KEY_OTHER_APPS, null).orEmpty().toSet())

    /** The other apps whose alarms Home Assistant is to know about, by package. See OtherAlarms. */
    val otherApps: StateFlow<Set<String>> = _otherApps.asStateFlow()

    fun setOtherApps(apps: Set<String>) {
        prefs.edit { putStringSet(KEY_OTHER_APPS, apps) }
        _otherApps.value = apps
    }

    private val _darkMode = MutableStateFlow(
        DarkMode.entries.firstOrNull { it.name == prefs.getString(KEY_DARK_MODE, null) } ?: DarkMode.AS_PHONE,
    )
    val darkMode: StateFlow<DarkMode> = _darkMode.asStateFlow()

    fun setDarkMode(mode: DarkMode) {
        prefs.edit { putString(KEY_DARK_MODE, mode.name) }
        _darkMode.value = mode
    }

    private val _ringing = MutableStateFlow(
        prefs.getString(KEY_RINGING, null)?.let { runCatching { Json.decodeFromString(Alarm.serializer(), it) }.getOrNull() },
    )

    /**
     * The alarm that rings now, as it was when it began, until somebody answers or it stops by itself. Also after a
     * restart of the phone: then nobody has answered yet.
     */
    val ringing: StateFlow<Alarm?> = _ringing.asStateFlow()

    fun setRinging(alarm: Alarm?) {
        if (alarm == _ringing.value) return
        prefs.edit { putString(KEY_RINGING, alarm?.let { Json.encodeToString(Alarm.serializer(), it) }) }
        _ringing.value = alarm
    }

    /** When an alarm last started to ring, or 0 if the user has changed an alarm since. */
    var lastRangAt: Long
        get() = prefs.getLong(KEY_LAST_RANG, 0)
        set(value) = prefs.edit { putLong(KEY_LAST_RANG, value) }

    /** The last time to skip, in epoch seconds, that Home Assistant asked for and that was dealt with. See HassSkip. */
    var skipHandled: Long?
        get() = prefs.getLong(KEY_SKIP_HANDLED, 0).takeIf { it != 0L }
        set(value) = prefs.edit { putLong(KEY_SKIP_HANDLED, value ?: 0) }

    /** What Home Assistant was told about the last skip, or is to be told. See HassSkipped. */
    var skipReport: SkipReport?
        get() = prefs.getLong(KEY_SKIPPED, 0).takeIf { it != 0L }?.let { SkipReport(it, prefs.getBoolean(KEY_SKIPPED_SENT, false)) }
        set(value) = prefs.edit {
            putLong(KEY_SKIPPED, value?.time ?: 0)
            putBoolean(KEY_SKIPPED_SENT, value?.sent ?: false)
        }

    /** Up to when it was logged why the app ended, see ProcessExits. */
    var lastExitSeen: Long
        get() = prefs.getLong(KEY_LAST_EXIT, 0)
        set(value) = prefs.edit { putLong(KEY_LAST_EXIT, value) }

    private companion object {
        const val KEY_SNOOZE = "snooze_minutes"
        const val KEY_SILENCE = "silence_after_minutes"
        const val KEY_FADE_IN = "fade_in"
        const val KEY_ALSO_SPEAKER = "also_speaker"
        const val KEY_VIBRATE = "vibrate"
        const val KEY_ON_LOCK_SCREEN = "on_lock_screen"
        const val KEY_UPDATE_CHECK = "update_check"
        const val KEY_BETAS = "betas"
        const val KEY_OTHER_APPS = "other_apps_for_hass"
        const val KEY_DARK_MODE = "dark_mode"
        const val KEY_LAST_RANG = "last_rang_at"
        const val KEY_RINGING = "ringing"
        const val KEY_SKIP_HANDLED = "skip_handled"
        const val KEY_SKIPPED = "skipped_time"
        const val KEY_SKIPPED_SENT = "skipped_time_sent"
        const val KEY_LAST_EXIT = "last_exit_seen"
    }
}
