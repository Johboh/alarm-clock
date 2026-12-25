package dev.johboh.alarmclock.ui.settings

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.johboh.alarmclock.container
import dev.johboh.alarmclock.hass.HassConfig
import dev.johboh.alarmclock.hass.HassResult
import dev.johboh.alarmclock.hass.HassWorker
import dev.johboh.alarmclock.hass.NO_ALARM
import dev.johboh.alarmclock.system.LocalNetwork
import dev.johboh.alarmclock.ui.formatDayAndTime
import kotlinx.coroutines.launch

/** With the names of the sensors, as typed, made into ids. */
private fun HassConfig.withIds() = copy(
    entityId = HassConfig.entity(entityId),
    skipEntityId = HassConfig.entity(skipEntityId),
    skippedEntityId = HassConfig.entity(skippedEntityId),
)

class HassViewModel(private val app: Application) : AndroidViewModel(app) {
    private val container = app.container
    private val store = container.hassSettings

    val status = store.status
    var form by mutableStateOf(store.config.value)
        private set
    var working by mutableStateOf(false)
        private set

    /** What came of the last test. */
    var result by mutableStateOf<HassResult?>(null)
        private set

    /** Sensors that Home Assistant doesn't have, and that needn't be there. */
    var missing by mutableStateOf(emptyList<String>())
        private set

    fun update(change: (HassConfig) -> HassConfig) {
        form = change(form)
        result = null
    }

    fun saveAndTest() {
        working = true
        result = null
        form = form.withIds()
        store.save(form)
        container.log.hass.info(
            "Settings saved: ${form.url}, ${form.entityId}, " + form.skipEntityId.ifEmpty { "no sensor for skipping" } + ", " +
                form.skippedEntityId.ifEmpty { "no sensor for the skipped alarm" },
        )
        viewModelScope.launch {
            val sync = container.hass.sync(test = true)
            val optional = if (sync is HassResult.Failed) {
                emptyMap()
            } else {
                mapOf(form.skipEntityId to container.hassSkip.check(test = true), form.skippedEntityId to container.hassSkipped.send(test = true))
            }
            val outcome = (listOf(sync) + optional.values).firstOrNull { it is HassResult.Failed } ?: HassResult.Ok
            missing = optional.filterValues { it == HassResult.Missing }.keys.toList()
            // The app is to look for a skip before the next alarm.
            container.changed(byUser = true)
            // No contact now: goes on trying in the background.
            if (outcome is HassResult.Failed && outcome.retry) HassWorker.start(app)
            result = outcome
            working = false
        }
    }

    fun remove() {
        form = HassConfig()
        store.save(form)
        container.log.hass.info("Settings removed")
        result = null
    }
}

@Suppress("DEPRECATION") // The new password field keeps its own state, beside that of the form.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HassScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val viewModel = viewModel { HassViewModel(context.applicationContext as Application) }
    val status by viewModel.status.collectAsStateWithLifecycle()
    val form = viewModel.form
    var showToken by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Home Assistant") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(scroll)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "The app sets a date and time sensor to your next alarm. Two more are for skipping. Make them in Home Assistant under Settings, " +
                    "Devices & services, Helpers: \"Date and/or time\", with both date and time.",
                style = MaterialTheme.typography.bodyMedium,
            )
            val url = form.url
            val ids = form.withIds()
            val entity = ids.entityId
            OutlinedTextField(
                value = form.address,
                onValueChange = { value -> viewModel.update { it.copy(address = value) } },
                label = { Text("Address") },
                placeholder = { Text("homeassistant.local") },
                supportingText = {
                    Text(
                        when {
                            form.address.isBlank() -> "Without http:// or a port it is http, port 8123."
                            url == null -> "This is not an address"
                            !url.isHttps && !LocalNetwork.isLocal(url.toString()) -> "$url is not encrypted: others can read what is sent. Use https://"
                            else -> url.toString()
                        },
                    )
                },
                isError = form.address.isNotBlank() && url == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = form.token,
                onValueChange = { value -> viewModel.update { it.copy(token = value) } },
                label = { Text("Long-lived access token") },
                supportingText = { Text("Made on your profile page in Home Assistant, under Security.") },
                trailingIcon = { TextButton(onClick = { showToken = !showToken }) { Text(if (showToken) "Hide" else "Show") } },
                visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = form.entityId,
                onValueChange = { value -> viewModel.update { it.copy(entityId = value) } },
                label = { Text("Sensor: next alarm") },
                supportingText = {
                    Text(
                        if (HassConfig.isEntity(entity)) {
                            "$entity, for every alarm that has no sensor of its own"
                        } else {
                            "A date and time sensor, such as ${HassConfig.DEFAULT_ENTITY}"
                        },
                    )
                },
                isError = !HassConfig.isEntity(entity),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OptionalSensor(
                label = "Sensor: skip alarm at",
                value = form.skipEntityId,
                onChange = { value -> viewModel.update { it.copy(skipEntityId = value) } },
                example = HassConfig.DEFAULT_SKIP_ENTITY,
                others = listOf(entity, ids.skippedEntityId),
                text = "Home Assistant sets it to the time of an alarm to skip that one. The app looks there 2 minutes before an alarm, " +
                    "and again just before it.",
                without = "Without it Home Assistant can't skip an alarm.",
            )
            OptionalSensor(
                label = "Sensor: skipped alarm",
                value = form.skippedEntityId,
                onChange = { value -> viewModel.update { it.copy(skippedEntityId = value) } },
                example = HassConfig.DEFAULT_SKIPPED_ENTITY,
                others = listOf(entity, ids.skipEntityId),
                text = "The app sets it to the time of an alarm that is skipped, here or by Home Assistant.",
                without = "Without it Home Assistant isn't told what is skipped.",
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = viewModel::saveAndTest,
                    enabled = ids.complete && ids.skippingOk && url != null && !viewModel.working,
                ) {
                    Text(if (viewModel.working) "Sending…" else "Save and send")
                }
                if (form != HassConfig()) TextButton(onClick = viewModel::remove, enabled = !viewModel.working) { Text("Remove") }
            }
            LaunchedEffect(viewModel.result) { if (viewModel.result != null) scroll.animateScrollTo(scroll.maxValue) }
            when (val result = viewModel.result) {
                null -> {}
                is HassResult.Failed -> Text(
                    result.message + if (result.retry) ". The app goes on trying." else ".",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.error,
                )
                else -> Text(
                    "Home Assistant has it: " + when (val sent = status[form.entityId]?.sent) {
                        null, NO_ALARM -> "no alarm."
                        else -> formatDayAndTime(context, sent * 1000) + "."
                    } + if (viewModel.missing.isEmpty()) "" else " It doesn't have ${viewModel.missing.joinToString(" and ")} yet. The rest works without.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

/** A date and time sensor that can be left out. */
@Composable
private fun OptionalSensor(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    example: String,
    /** The sensors that are used for something else. */
    others: List<String>,
    text: String,
    without: String,
) {
    val id = HassConfig.entity(value)
    val taken = id.isNotEmpty() && id in others
    val ok = id.isEmpty() || HassConfig.isEntity(id) && !taken
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text("$label (optional)") },
        placeholder = { Text(example) },
        supportingText = {
            Text(
                when {
                    id.isEmpty() -> "$without For example $example"
                    taken -> "Every sensor has to be another one"
                    ok -> "$id. $text"
                    else -> "A date and time sensor, such as $example"
                },
            )
        },
        isError = !ok,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}
