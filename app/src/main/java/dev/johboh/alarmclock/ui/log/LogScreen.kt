package dev.johboh.alarmclock.ui.log

import android.app.Application
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.container
import dev.johboh.alarmclock.hass.HassStatus
import dev.johboh.alarmclock.hass.NO_ALARM
import dev.johboh.alarmclock.hass.PublishState
import dev.johboh.alarmclock.hass.publishState
import dev.johboh.alarmclock.hass.publishedTo
import dev.johboh.alarmclock.hass.whileRinging
import dev.johboh.alarmclock.log.EventLog
import dev.johboh.alarmclock.log.LogCategory
import dev.johboh.alarmclock.log.LogEvent
import dev.johboh.alarmclock.log.LogLevel
import dev.johboh.alarmclock.log.logTimeExact
import dev.johboh.alarmclock.other.of
import dev.johboh.alarmclock.ui.CopySensorButton
import dev.johboh.alarmclock.ui.HassHouse
import dev.johboh.alarmclock.ui.formatDayAndTime
import dev.johboh.alarmclock.ui.hassText
import dev.johboh.alarmclock.ui.theme.waiting
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn

/** What the log shows. [category] null is everything. */
data class LogFilter(val category: LogCategory? = null, val problemsOnly: Boolean = false)

/** What Home Assistant has to do with the alarm whose house was tapped. */
data class HassOfAlarm(val alarm: Alarm, val state: PublishState, val entity: String, val status: HassStatus)

class LogViewModel(app: Application, alarmId: Long) : AndroidViewModel(app) {
    private val container = app.container
    private val whileShown = SharingStarted.WhileSubscribed(5_000)

    // From a house it starts with what that is about.
    val filter = MutableStateFlow(LogFilter(LogCategory.HASS.takeIf { alarmId != 0L }))

    /** Null until read. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val events = filter.flatMapLatest { filter ->
        container.log.observe(
            categories = filter.category?.let(::listOf) ?: LogCategory.entries,
            levels = if (filter.problemsOnly) listOf(LogLevel.WARN, LogLevel.ERROR) else LogLevel.entries,
        )
    }.stateIn(viewModelScope, whileShown, null)

    private val forHass = combine(container.alarms.observeAll(), container.settings.ringing) { alarms, ringing -> alarms.map { it.whileRinging(ringing) } }

    private val others = combine(container.others.alarms, container.settings.otherApps) { alarms, apps -> alarms.of(apps) }

    val hass = combine(forHass, container.hassSettings.config, container.hassSettings.status, others) { alarms, config, status, others ->
        val alarm = alarms.find { it.id == alarmId } ?: return@combine null
        val state = publishState(alarm, alarms, config, status, others) ?: return@combine null
        val entity = alarm.publishedTo(config) ?: return@combine null
        HassOfAlarm(alarm, state, entity, status[entity] ?: HassStatus())
    }.stateIn(viewModelScope, whileShown, null)
}

/** The log, and above it what the house of alarm [alarmId] means, if that is not 0. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogScreen(alarmId: Long, onOpenHass: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val viewModel = viewModel { LogViewModel(context.applicationContext as Application, alarmId) }
    val events by viewModel.events.collectAsStateWithLifecycle()
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    val hass by viewModel.hass.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Log") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 16.dp)) {
            hass?.let { item(key = "hass") { HassCard(it, onOpenHass) } }
            item(key = "filter") { Filters(filter) { viewModel.filter.value = it } }
            val shown = events ?: return@LazyColumn
            if (shown.isEmpty()) {
                item(key = "empty") {
                    Text(
                        if (filter.problemsOnly) "There were no problems in the last ${EventLog.KEEP_DAYS} days." else "Nothing has happened yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            items(shown, key = { it.id }) { event ->
                EventRow(event)
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun HassCard(hass: HassOfAlarm, onOpenHass: () -> Unit) {
    val context = LocalContext.current
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HassHouse(hass.state)
                Text(hassText(hass.state), style = MaterialTheme.typography.titleMedium)
            }
            if (hass.state == PublishState.NOT_SET_UP) {
                Text("It won't know about this alarm until you set up the connection.", style = MaterialTheme.typography.bodyMedium)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Sensor: ${hass.entity}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    CopySensorButton(hass.entity)
                }
                Text(sensorText(context, hass.status, failed = hass.state == PublishState.FAILED), style = MaterialTheme.typography.bodyMedium)
                hass.status.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
            }
            TextButton(onClick = onOpenHass, modifier = Modifier.align(Alignment.End)) { Text("Home Assistant settings") }
        }
    }
}

/** "It is set to tomorrow 06:45", and when that was. */
private fun sensorText(context: Context, status: HassStatus, failed: Boolean): String {
    val time = when (val sent = status.sent) {
        null -> return "The app doesn't know yet what it is set to"
        NO_ALARM -> "\"no alarm\""
        else -> formatDayAndTime(context, sent * 1000)
    }
    return (if (failed) "It was last set to " else "It is set to ") + time + (status.sentAt?.let { " (checked ${formatDayAndTime(context, it)})" } ?: "")
}

@Composable
private fun Filters(filter: LogFilter, onChange: (LogFilter) -> Unit) {
    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        @Composable
        fun category(category: LogCategory, name: String) = FilterChip(
            selected = filter.category == category,
            onClick = { onChange(filter.copy(category = category.takeIf { filter.category != it })) },
            label = { Text(name) },
        )
        category(LogCategory.ALARM, "Alarms")
        category(LogCategory.HASS, "Home Assistant")
        FilterChip(
            selected = filter.problemsOnly,
            onClick = { onChange(filter.copy(problemsOnly = !filter.problemsOnly)) },
            label = { Text("Problems only") },
        )
    }
}

@Composable
private fun EventRow(event: LogEvent) {
    val dot = when (event.level) {
        LogLevel.INFO -> Color.Transparent
        LogLevel.WARN -> MaterialTheme.colorScheme.waiting
        LogLevel.ERROR -> MaterialTheme.colorScheme.error
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.padding(top = 4.dp).size(8.dp).background(dot, CircleShape))
        Column(Modifier.weight(1f)) {
            Text(
                "${logTimeExact(event.time)} · " + when (event.category) {
                    LogCategory.ALARM -> "alarm"
                    LogCategory.HASS -> "Home Assistant"
                    LogCategory.APP -> "app"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                event.message,
                style = MaterialTheme.typography.bodyMedium,
                color = if (event.level == LogLevel.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
