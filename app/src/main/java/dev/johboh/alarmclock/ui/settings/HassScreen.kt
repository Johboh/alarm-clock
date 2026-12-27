package dev.johboh.alarmclock.ui.settings

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.johboh.alarmclock.container
import dev.johboh.alarmclock.hass.HassCheck
import dev.johboh.alarmclock.hass.HassConfig
import dev.johboh.alarmclock.hass.HassResult
import dev.johboh.alarmclock.system.LocalNetwork
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** With the names of the sensors, as typed, made into ids. */
private fun HassConfig.withIds() = copy(
    entityId = HassConfig.entity(entityId),
    skipEntityId = HassConfig.entity(skipEntityId),
    skippedEntityId = HassConfig.entity(skippedEntityId),
)

/** Something to ask before the page is left. */
enum class HassQuestion { DISCARD, UNTESTED, FAILED, REMOVE }

class HassViewModel(app: Application) : AndroidViewModel(app) {
    private val container = app.container
    private val store = container.hassSettings
    private val saved = store.config.value

    var form by mutableStateOf(saved)
        private set

    val isDirty: Boolean get() = form.withIds() != saved

    /** To save it like this takes away the connection that there is. */
    val removes: Boolean get() = form.isEmpty && !saved.isEmpty

    /** What came of the test of [form], if there was one since it was changed. */
    var check by mutableStateOf<HassCheck?>(null)
        private set

    /** Why [form] can't be tested or saved. */
    var mistake by mutableStateOf<String?>(null)
        private set
    var question by mutableStateOf<HassQuestion?>(null)

    private var testing by mutableStateOf<Job?>(null)
    val isTesting: Boolean get() = testing != null

    fun update(change: (HassConfig) -> HassConfig) {
        form = change(form)
        stopTest()
        check = null
        mistake = null
    }

    fun test() {
        val config = form.withIds()
        check = null
        mistake = config.mistake ?: "Fill in the address and the access token first".takeIf { config.isEmpty }
        if (mistake != null) return
        testing = viewModelScope.launch {
            check = container.testConnection(config)
            testing = null
        }
    }

    private fun stopTest() {
        testing?.cancel()
        testing = null
    }

    /** Saves [form], or asks first. */
    fun trySave(onDone: () -> Unit) {
        mistake = form.withIds().mistake
        if (mistake != null) return
        when {
            removes -> question = HassQuestion.REMOVE
            form.isEmpty || check?.result == HassResult.Ok -> save(onDone)
            else -> question = if (check == null) HassQuestion.UNTESTED else HassQuestion.FAILED
        }
    }

    fun save(onDone: () -> Unit) {
        stopTest()
        val config = form.withIds()
        store.save(config)
        container.log.hass.info(
            if (config.isEmpty) {
                "Settings saved: no connection"
            } else {
                "Settings saved: ${config.url}, ${config.entityId}, " + config.skipEntityId.ifEmpty { "no sensor for skipping" } + ", " +
                    config.skippedEntityId.ifEmpty { "no sensor for the skipped alarm" }
            },
        )
        // Goes on after the page is closed.
        container.appScope.launch { container.connectionSaved() }
        onDone()
    }
}

@Suppress("DEPRECATION") // The new password field keeps its own state, beside that of the form.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HassScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val viewModel = viewModel { HassViewModel(context.applicationContext as Application) }
    val form = viewModel.form
    var showToken by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()

    fun back() = if (viewModel.isDirty) viewModel.question = HassQuestion.DISCARD else onBack()
    BackHandler(enabled = viewModel.isDirty) { viewModel.question = HassQuestion.DISCARD }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Home Assistant") },
                navigationIcon = {
                    IconButton(onClick = ::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                // The keyboard covers the navigation bar, which is part of the padding already.
                .consumeWindowInsets(padding)
                .imePadding()
                .verticalScroll(scroll)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "The app can tell Home Assistant when your next alarm rings, and Home Assistant can skip an alarm for you. Both use date and " +
                    "time sensors that you create in Home Assistant: go to Settings, Devices & services, Helpers, and add a \"Date and/or " +
                    "time\" helper with both date and time.",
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
                            viewModel.removes -> "If you save without an address and a token, the connection is removed."
                            form.address.isBlank() -> "For example homeassistant.local or https://home.example.com"
                            url == null -> "This doesn't look like an address"
                            !url.isHttps && !LocalNetwork.isLocal(url.toString()) -> "The connection to $url is not encrypted, so others may be able to read what is sent. Use https:// instead."
                            // Something was added to what is typed, such as the port.
                            url.toString().trimEnd('/') != form.address.trim().trimEnd('/') -> "This becomes $url"
                            else -> ""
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
                supportingText = { Text("You create one in Home Assistant: open your profile, and then Security.") },
                trailingIcon = { TextButton(onClick = { showToken = !showToken }) { Text(if (showToken) "Hide" else "Show") } },
                visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = form.entityId,
                onValueChange = { value -> viewModel.update { it.copy(entityId = value) } },
                label = { Text("Sensor for the next alarm") },
                supportingText = {
                    Text(
                        if (HassConfig.isEntity(entity)) {
                            becomes(form.entityId) + "The app sets this sensor to the time of your next alarm. An alarm can also have a sensor of its own."
                        } else {
                            "This has to be a date and time sensor, for example ${HassConfig.DEFAULT_ENTITY}"
                        },
                    )
                },
                isError = !HassConfig.isEntity(entity),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OptionalSensor(
                label = "Sensor for skipping an alarm",
                value = form.skipEntityId,
                onChange = { value -> viewModel.update { it.copy(skipEntityId = value) } },
                example = HassConfig.DEFAULT_SKIP_ENTITY,
                others = listOf(entity, ids.skippedEntityId),
                text = "When Home Assistant sets this sensor to the time of an alarm, that alarm is skipped. If you have snoozed the alarm, the snooze " +
                    "ends. The app checks this 2 minutes before an alarm, and again just before it rings.",
                without = "Fill this in if you want Home Assistant to be able to skip an alarm.",
            )
            OptionalSensor(
                label = "Sensor for the skipped alarm",
                value = form.skippedEntityId,
                onChange = { value -> viewModel.update { it.copy(skippedEntityId = value) } },
                example = HassConfig.DEFAULT_SKIPPED_ENTITY,
                others = listOf(entity, ids.skipEntityId),
                text = "When an alarm is skipped, by you or by Home Assistant, the app sets this sensor to the time of that alarm.",
                without = "Fill this in if you want Home Assistant to know which alarm was skipped.",
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = viewModel::test, enabled = !viewModel.isTesting) {
                    Text(if (viewModel.isTesting) "Testing…" else "Test connection")
                }
                Button(onClick = { viewModel.trySave(onBack) }, enabled = viewModel.isDirty) { Text("Save") }
            }
            val check = viewModel.check
            val failure = viewModel.mistake ?: (check?.result as? HassResult.Failed)?.message
            LaunchedEffect(check, failure) { if (check != null || failure != null) scroll.animateScrollTo(scroll.maxValue) }
            if (failure != null) {
                Text("$failure.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
            } else if (check != null) {
                Text(
                    "The connection works." + (if (viewModel.isDirty) " Save your changes to use it." else "") + if (check.missing.isEmpty()) {
                        ""
                    } else {
                        " Home Assistant doesn't have ${check.missing.joinToString(" or ")} yet, but you only need that for skipping alarms."
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }

    viewModel.question?.let { question ->
        Question(
            question,
            onConfirm = {
                viewModel.question = null
                if (question == HassQuestion.DISCARD) onBack() else viewModel.save(onBack)
            },
            onDismiss = { viewModel.question = null },
        )
    }
}

@Composable
private fun Question(question: HassQuestion, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val (title, text, confirm) = when (question) {
        HassQuestion.DISCARD -> Triple("Discard your changes?", "What you have changed for the connection will not be saved.", "Discard")
        HassQuestion.UNTESTED -> Triple("Save anyway?", "You haven't tested this connection, so it may not work.", "Save anyway")
        HassQuestion.FAILED -> Triple("Save anyway?", "The test of this connection failed, so Home Assistant may not know about your alarms.", "Save anyway")
        HassQuestion.REMOVE -> Triple("Remove the connection?", "Home Assistant won't know about your alarms any more, and can't skip them.", "Remove")
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Keep editing") } },
    )
}

/** What the name [typed] is made into, if that is something else: "Next alarm" is input_datetime.next_alarm. */
private fun becomes(typed: String): String = HassConfig.entity(typed).let { if (it == typed.trim()) "" else "This becomes $it. " }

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
                    id.isEmpty() -> "$without For example: $example"
                    taken -> "This sensor is already used for something else. Choose another one."
                    ok -> becomes(value) + text
                    else -> "This has to be a date and time sensor, for example $example"
                },
            )
        },
        isError = !ok,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}
