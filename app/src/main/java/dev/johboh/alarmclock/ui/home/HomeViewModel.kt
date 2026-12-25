package dev.johboh.alarmclock.ui.home

import android.app.Application
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.container
import dev.johboh.alarmclock.other.OtherAlarm
import dev.johboh.alarmclock.system.SystemStatus
import dev.johboh.alarmclock.ui.untilText
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class HomeViewModel(private val app: Application) : AndroidViewModel(app) {
    private val container = app.container
    private val whileShown = SharingStarted.WhileSubscribed(5_000)

    /** Null until read. */
    val alarms = container.alarms.observeAll().stateIn(viewModelScope, whileShown, null)
    val hass = container.hassSettings.config
    val hassStatus = container.hassSettings.status
    val ringing = container.settings.ringing
    val others = container.others.alarms

    /** All that are in the list, also those without an alarm now. */
    val appsWithAlarms = container.others.apps.map { apps -> apps.filter(container.otherApps::isInstalled) }
        .stateIn(viewModelScope, whileShown, emptyList())

    /** Those that Home Assistant is to know about. */
    val otherApps = container.settings.otherApps

    /** Changes with the minute. */
    val now = flow {
        while (true) {
            val now = System.currentTimeMillis()
            emit(now)
            delay(60_000 - now % 60_000)
        }
    }.stateIn(viewModelScope, whileShown, System.currentTimeMillis())

    private val _status = MutableStateFlow<SystemStatus?>(null)
    val status = _status.asStateFlow()

    fun refreshStatus() {
        viewModelScope.launch { _status.value = SystemStatus.read(app).also(container::logProblems) }
    }

    fun setEnabled(alarm: Alarm, on: Boolean) {
        viewModelScope.launch {
            val next = container.alarms.setEnabled(alarm.id, on)?.nextAt
            container.notifications.clearSnoozed(alarm.id)
            if (next != null) toast("This alarm rings ${untilText(next - System.currentTimeMillis())}")
        }
    }

    fun skip(alarm: Alarm) {
        viewModelScope.launch { alarm.nextAt?.let { container.alarms.skip(alarm.id, it) } }
    }

    fun unskip(alarm: Alarm, at: Long) {
        viewModelScope.launch { container.alarms.unskip(alarm.id, at) }
    }

    fun nameOf(app: String) = container.otherApps.name(app)

    fun iconOf(app: String) = container.otherApps.icon(app)

    fun setOtherForHass(app: String, on: Boolean) {
        viewModelScope.launch { container.setOtherForHass(app, on) }
        val of = if (app == OtherAlarm.UNNAMED) "apps without a name" else nameOf(app)
        toast(if (on) "Home Assistant will know about the alarms from $of" else "Home Assistant won't know about the alarms from $of")
    }

    fun open(app: String, alarm: OtherAlarm?) {
        if (!container.otherApps.open(app, alarm)) toast("This app can't be opened from here")
    }

    private fun toast(text: String) = Toast.makeText(app, text, Toast.LENGTH_SHORT).show()

    /** [ids] is the whole list, as it is to be. */
    fun reorder(ids: List<Long>) {
        viewModelScope.launch { container.alarms.reorder(ids) }
    }

    fun cancelSnooze(alarm: Alarm) {
        viewModelScope.launch {
            container.alarms.cancelSnooze(alarm.id)
            container.notifications.clearSnoozed(alarm.id)
        }
    }
}
