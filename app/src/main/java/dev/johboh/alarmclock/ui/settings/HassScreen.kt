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

    fun update(change: (HassConfig) -> HassConfig) {
        form = change(form)
        result = null
    }

    fun saveAndTest() {
        working = true
        result = null
        form = form.copy(entityId = HassConfig.entity(form.entityId), skipButton = HassConfig.button(form.skipButton))
        store.save(form)
        container.log.hass.info(
            "Settings saved: ${form.url}, ${form.entityId}" + if (form.skipButton.isEmpty()) "" else ", ${form.skipButton}",
        )
        viewModelScope.launch {
            val outcome = container.hass.sync(test = true).let { if (it is HassResult.Failed) it else container.hassSkip.check(test = true) }
            // The app is to ask for the button before the next alarm.
            container.changed(byUser = true)
            // No contact now: goes on trying in the background.
            if (outcome is HassResult.Failed && outcome.retry) HassWorker.start(app)
            result = outcome
            working = false
        }
    }

    fun remove() {
        form = HassConfig(skipAtOnce = form.skipAtOnce)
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
                "The app sets a date and time sensor to your next alarm. Make the sensor in Home Assistant under Settings, " +
                    "Devices & services, Helpers: \"Date and/or time\", with both date and time.",
                style = MaterialTheme.typography.bodyMedium,
            )
            val url = form.url
            val entity = HassConfig.entity(form.entityId)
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
                label = { Text("Sensor") },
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
            val button = HassConfig.button(form.skipButton)
            val buttonOk = button.isEmpty() || HassConfig.isButton(button)
            OutlinedTextField(
                value = form.skipButton,
                onValueChange = { value -> viewModel.update { it.copy(skipButton = value) } },
                label = { Text("Skip button (optional)") },
                placeholder = { Text(HassConfig.EXAMPLE_BUTTON) },
                supportingText = {
                    Text(
                        when {
                            button.isEmpty() -> "A button in Home Assistant, pressed there to skip the next alarm. For example when you are already up."
                            buttonOk -> "$button. The app looks if it was pressed 2 minutes before an alarm, and again just before it."
                            else -> "A button, such as ${HassConfig.EXAMPLE_BUTTON}"
                        },
                    )
                },
                isError = !buttonOk,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = viewModel::saveAndTest,
                    enabled = form.copy(entityId = entity).complete && buttonOk && url != null && !viewModel.working,
                ) {
                    Text(if (viewModel.working) "Sending…" else "Save and send")
                }
                if (form != HassConfig(skipAtOnce = form.skipAtOnce)) TextButton(onClick = viewModel::remove, enabled = !viewModel.working) { Text("Remove") }
            }
            LaunchedEffect(viewModel.result) { if (viewModel.result != null) scroll.animateScrollTo(scroll.maxValue) }
            when (val result = viewModel.result) {
                null -> {}
                HassResult.Ok -> Text(
                    "Home Assistant has it: " + when (val sent = status[form.entityId]?.sent) {
                        null, NO_ALARM -> "no alarm."
                        else -> formatDayAndTime(context, sent * 1000) + "."
                    } + if (form.skipButton.isEmpty()) "" else " The skip button is there.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                is HassResult.Failed -> Text(
                    result.message + if (result.retry) ". The app goes on trying." else ".",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}
