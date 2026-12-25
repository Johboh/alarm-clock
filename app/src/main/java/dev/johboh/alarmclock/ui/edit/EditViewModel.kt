package dev.johboh.alarmclock.ui.edit

import android.app.Application
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.alarm.AlarmSound
import dev.johboh.alarmclock.container
import dev.johboh.alarmclock.hass.HassConfig
import dev.johboh.alarmclock.ui.untilText
import kotlinx.coroutines.launch
import java.io.IOException

/** [id] 0 is a new alarm. Nothing is kept until [save]. */
class EditViewModel(private val app: Application, private val id: Long) : AndroidViewModel(app) {
    private val container = app.container
    private var saved = Alarm(hour = 7, minute = 0)

    val isNew = id == 0L
    val hass = container.hassSettings.config
    val ring = container.settings.ring

    var loaded by mutableStateOf(isNew)
        private set
    var alarm by mutableStateOf(saved)
        private set
    var soundError by mutableStateOf<String?>(null)
        private set
    var copyingSound by mutableStateOf(false)
        private set

    /** What is wrong with the sensor of its own, if it has one. */
    val entityError: String? get() {
        val entity = HassConfig.entity(alarm.entityId).takeIf { alarm.publish && it.isNotEmpty() } ?: return null
        return when {
            !HassConfig.isEntity(entity) -> "$entity can't be a sensor: it has to start with input_datetime."
            entity in listOf(hass.value.skipEntityId, hass.value.skippedEntityId) -> "$entity is already used for skipping alarms. Choose another one."
            else -> null
        }
    }

    val isDirty: Boolean get() = alarm != saved

    init {
        if (!isNew) {
            viewModelScope.launch {
                container.alarms.get(id)?.let {
                    saved = it
                    alarm = it
                }
                loaded = true
            }
        }
    }

    fun update(change: (Alarm) -> Alarm) {
        alarm = change(alarm)
    }

    fun setSound(sound: AlarmSound) {
        soundError = null
        update { it.copy(sound = sound) }
    }

    /** Keeps the sound it had if [uri] can't be used. */
    fun setSound(uri: Uri, title: String) {
        soundError = null
        copyingSound = true
        viewModelScope.launch {
            try {
                setSound(container.sounds.add(uri, title))
            } catch (e: IOException) {
                soundError = "${e.message}. The sound was not changed."
            }
            copyingSound = false
        }
    }

    /** Saving also turns the alarm on: that is why one sets a time. */
    fun save(onDone: () -> Unit) {
        viewModelScope.launch {
            val next = container.alarms.save(
                alarm.copy(enabled = true, label = alarm.label.trim(), entityId = HassConfig.entity(alarm.entityId)),
            ).nextAt
            container.notifications.clearSnoozed(id)
            if (next != null) Toast.makeText(app, "This alarm rings ${untilText(next - System.currentTimeMillis())}", Toast.LENGTH_SHORT).show()
            onDone()
        }
    }

    fun delete(onDone: () -> Unit) {
        viewModelScope.launch {
            container.alarms.delete(id)
            container.notifications.clearSnoozed(id)
            onDone()
        }
    }
}
