package dev.johboh.alarmclock.ui.edit

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.johboh.alarmclock.alarm.AlarmSound
import dev.johboh.alarmclock.alarm.Days
import dev.johboh.alarmclock.alarm.SoundKind
import dev.johboh.alarmclock.hass.HassConfig
import dev.johboh.alarmclock.ui.ChoiceRow
import dev.johboh.alarmclock.ui.CopySensorButton
import dev.johboh.alarmclock.ui.SectionTitle
import dev.johboh.alarmclock.ui.SwitchRow
import dev.johboh.alarmclock.ui.weekOf
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditScreen(id: Long, onOpenHass: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val viewModel = viewModel { EditViewModel(context.applicationContext as Application, id) }
    val hass by viewModel.hass.collectAsStateWithLifecycle()
    val ring by viewModel.ring.collectAsStateWithLifecycle()
    var confirmDiscard by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    fun back() = if (viewModel.isDirty) confirmDiscard = true else onDone()
    BackHandler(enabled = viewModel.isDirty) { confirmDiscard = true }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (viewModel.isNew) "New alarm" else "Edit alarm") },
                navigationIcon = {
                    IconButton(onClick = ::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
                actions = {
                    if (!viewModel.isNew) {
                        IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Default.Delete, contentDescription = "Delete") }
                    }
                    TextButton(onClick = { viewModel.save(onDone) }, enabled = viewModel.loaded && !viewModel.copyingSound && viewModel.entityError == null) { Text("Save") }
                },
            )
        },
    ) { padding ->
        if (!viewModel.loaded) return@Scaffold
        val alarm = viewModel.alarm
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            val time = rememberTimePickerState(alarm.hour, alarm.minute, DateFormat.is24HourFormat(context))
            LaunchedEffect(time) {
                snapshotFlow { time.hour to time.minute }.collect { (hour, minute) ->
                    viewModel.update { it.copy(hour = hour, minute = minute) }
                }
            }
            var typed by rememberSaveable { mutableStateOf(false) }
            Column(Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (typed) {
                    TimeFields(time.hour, time.minute, time.is24hour) { hour, minute ->
                        time.hour = hour
                        time.minute = minute
                    }
                } else {
                    TimePicker(time)
                }
                TextButton(onClick = { typed = !typed }) { Text(if (typed) "Use the clock face instead" else "Type the time instead") }
            }

            SectionTitle("Repeat")
            Repeat(alarm.days) { days -> viewModel.update { it.copy(days = days) } }

            SectionTitle("Name, sound and vibration")
            OutlinedTextField(
                value = alarm.label,
                onValueChange = { label -> viewModel.update { it.copy(label = label) } },
                label = { Text("Name (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            SoundRow(viewModel, alarm.sound)
            val vibrates = ring.vibrate
            ChoiceRow("Vibration", alarm.vibrate, listOf(null, true, false), { vibrationText(it, vibrates) }) { choice ->
                viewModel.update { it.copy(vibrate = choice) }
            }

            SectionTitle("Home Assistant")
            SwitchRow(
                "Tell Home Assistant about this alarm",
                alarm.publish,
                { on -> viewModel.update { it.copy(publish = on) } },
                text = "Home Assistant will know when the alarm rings, and can for example turn on the lights. If you do this for several alarms, " +
                    "it knows about the one that rings first.",
            )
            if (alarm.publish) {
                OutlinedTextField(
                    value = alarm.entityId,
                    onValueChange = { entity -> viewModel.update { it.copy(entityId = entity) } },
                    label = { Text("Another sensor (optional)") },
                    placeholder = { Text(hass.entityId) },
                    supportingText = {
                        Text(
                            viewModel.entityError ?: if (alarm.entityId.isBlank()) {
                                "Leave this empty to use the sensor from the settings, ${hass.entityId}"
                            } else {
                                "This alarm is sent to ${alarm.entityId.trim()}"
                            },
                        )
                    },
                    trailingIcon = alarm.entityId.trim().takeIf(HassConfig::isEntity)?.let { { CopySensorButton(it) } },
                    isError = viewModel.entityError != null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (alarm.publish && !hass.complete) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "You haven't set up Home Assistant yet, so it won't know about this alarm.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onOpenHass) { Text("Set up") }
                }
            }
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard your changes?") },
            text = { Text("What you have changed for this alarm will not be saved.") },
            confirmButton = { TextButton(onClick = onDone) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Keep editing") } },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this alarm?") },
            text = { Text("It will be removed from the list and won't ring again.") },
            confirmButton = { TextButton(onClick = { viewModel.delete(onDone) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

/** The usual choices in one tap, and any days below them. */
@Composable
private fun Repeat(days: Int, onChange: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((choice, name) in listOf(Days.ONCE to "Once", Days.EVERY_DAY to "Every day", Days.WEEKDAYS to "Weekdays")) {
            FilterChip(selected = days == choice, onClick = { onChange(choice) }, label = { Text(name) })
        }
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (day in weekOf()) {
            DayButton(day, Days.has(days, day), { onChange(Days.toggle(days, day)) }, Modifier.weight(1f))
        }
    }
}

/** A chip has too much space around its text for seven in a row. */
@Composable
private fun DayButton(day: DayOfWeek, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(
        checked = selected,
        onCheckedChange = { onClick() },
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = if (selected) colors.secondaryContainer else colors.surface,
        contentColor = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
        border = if (selected) null else BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Box(Modifier.heightIn(min = 40.dp), contentAlignment = Alignment.Center) {
            Text(
                day.getDisplayName(TextStyle.SHORT, Locale.ENGLISH),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.semantics { contentDescription = day.getDisplayName(TextStyle.FULL, Locale.ENGLISH) },
            )
        }
    }
}

@Composable
private fun SoundRow(viewModel: EditViewModel, sound: AlarmSound) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    val list = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val uri = result.data?.let { IntentCompat.getParcelableExtra(it, RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java) }
        when {
            uri == null -> viewModel.setSound(AlarmSound(SoundKind.SILENT))
            RingtoneManager.isDefault(uri) -> viewModel.setSound(AlarmSound())
            else -> viewModel.setSound(uri, RingtoneManager.getRingtone(context, uri)?.getTitle(context) ?: "Sound")
        }
    }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.setSound(uri, fileName(context, uri))
    }

    Box {
        Row(
            Modifier.fillMaxWidth().clickable { menu = true }.heightIn(min = 64.dp).padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Sound", style = MaterialTheme.typography.bodyLarge)
                Text(
                    soundName(sound),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                viewModel.soundError?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
            if (viewModel.copyingSound) CircularProgressIndicator(Modifier.size(24.dp)) else Icon(Icons.Default.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Choose one of the phone's sounds") }, onClick = {
                menu = false
                list.launch(soundListIntent(sound))
            })
            DropdownMenuItem(text = { Text("Choose a file on the phone") }, onClick = {
                menu = false
                file.launch(arrayOf("audio/*", "application/ogg"))
            })
            DropdownMenuItem(text = { Text("No sound") }, onClick = {
                menu = false
                viewModel.setSound(AlarmSound(SoundKind.SILENT))
            })
        }
    }
}

/** [choice] is null for as in the settings, where it is [inSettings]. */
private fun vibrationText(choice: Boolean?, inSettings: Boolean): String = when (choice) {
    null -> "Same as in the settings (${if (inSettings) "on" else "off"})"
    true -> "Always vibrate"
    false -> "Never vibrate"
}

private fun soundName(sound: AlarmSound): String = when (sound.kind) {
    SoundKind.DEFAULT -> "The phone's default alarm sound"
    SoundKind.SILENT -> "No sound"
    SoundKind.FILE -> sound.title
}

/** Android's own list of alarm sounds, which plays them as they are tapped. */
private fun soundListIntent(sound: AlarmSound): Intent {
    val default = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
    val chosen = when (sound.kind) {
        SoundKind.DEFAULT -> default
        SoundKind.FILE -> sound.source.toUri()
        SoundKind.SILENT -> null
    }
    return Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
        .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
        .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Alarm sound")
        .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
        .putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, default)
        .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
        .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, chosen)
}

private fun fileName(context: Context, uri: Uri): String =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0)?.substringBeforeLast('.') else null
    } ?: "Your own sound"
