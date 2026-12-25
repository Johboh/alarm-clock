package dev.johboh.alarmclock.alarm

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable
import java.util.Locale

@Serializable
@Entity(tableName = "alarms")
data class Alarm(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val hour: Int,
    val minute: Int,
    /** The days it repeats on, see [Days]; [Days.ONCE] rings once and then turns itself off. */
    val days: Int = Days.ONCE,
    val label: String = "",
    val enabled: Boolean = true,
    @Embedded(prefix = "sound_") val sound: AlarmSound = AlarmSound(),
    val vibrate: Boolean = true,
    /** Its time goes to Home Assistant. */
    val publish: Boolean = false,
    /** The date and time helper for it there, or blank for the one in the settings. */
    val entityId: String = "",
    /** Its place in the list, which the user chooses. */
    val position: Int = 0,
    /** When it rings next by its time and days, in epoch milliseconds. Null when it is off, or was for once and has rung. */
    val nextAt: Long? = null,
    /** When it rings again after a snooze. */
    val snoozedUntil: Long? = null,
    /** The time that the user chose to skip: [nextAt] is the one after it. Of no meaning once it has passed. */
    val skippedAt: Long? = null,
) {
    val snoozed: Boolean get() = snoozedUntil != null

    /** When it makes a noise next, as Android was told. */
    val ringsAt: Long? get() = listOfNotNull(nextAt, snoozedUntil).minOrNull()

    val repeats: Boolean get() = days != Days.ONCE

    /** For the log: "06:45 Work". */
    val logName: String get() = String.format(Locale.ENGLISH, "%02d:%02d %s", hour, minute, label).trim()

    fun isSkipping(now: Long): Boolean = enabled && skippedAt != null && skippedAt > now
}

enum class SoundKind {
    /** The phone's own alarm sound, whichever that is when the alarm rings. */
    DEFAULT,

    /** A copy the app keeps, see SoundStore. */
    FILE,

    SILENT,
}

@Serializable
data class AlarmSound(
    val kind: SoundKind = SoundKind.DEFAULT,
    /** The copy's file name. */
    val file: String = "",
    val title: String = "",
    /** Where it was copied from, to show it as chosen in Android's sound list. */
    val source: String = "",
)
