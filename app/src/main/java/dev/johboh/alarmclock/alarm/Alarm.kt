package dev.johboh.alarmclock.alarm

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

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
    /** When it rings next, in epoch milliseconds, as Android was told. Null when it is off. */
    val nextAt: Long? = null,
    /** [nextAt] is the end of a snooze. */
    val snoozed: Boolean = false,
)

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
