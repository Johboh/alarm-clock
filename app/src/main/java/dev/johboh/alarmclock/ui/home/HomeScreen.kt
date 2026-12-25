package dev.johboh.alarmclock.ui.home

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.hass.HassConfig
import dev.johboh.alarmclock.hass.HassStatus
import dev.johboh.alarmclock.hass.PublishState
import dev.johboh.alarmclock.hass.publishState
import dev.johboh.alarmclock.hass.publishedTo
import dev.johboh.alarmclock.system.LocalNetwork
import dev.johboh.alarmclock.system.SystemStatus
import dev.johboh.alarmclock.ui.WarningCard
import dev.johboh.alarmclock.ui.dayText
import dev.johboh.alarmclock.ui.formatTime
import dev.johboh.alarmclock.ui.repeatText
import dev.johboh.alarmclock.ui.skipText
import dev.johboh.alarmclock.ui.untilText
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onAdd: () -> Unit, onEdit: (Long) -> Unit, onOpenSettings: () -> Unit, onOpenHass: () -> Unit) {
    val context = LocalContext.current
    val viewModel = viewModel { HomeViewModel(context.applicationContext as Application) }
    val alarms by viewModel.alarms.collectAsStateWithLifecycle()
    val now by viewModel.now.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val hass by viewModel.hass.collectAsStateWithLifecycle()
    val hassStatus by viewModel.hassStatus.collectAsStateWithLifecycle()

    LifecycleResumeEffect(Unit) {
        viewModel.refreshStatus()
        onPauseOrDispose { }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Alarm Clock") },
                actions = {
                    IconButton(onClick = onOpenSettings) { Icon(Icons.Default.Settings, contentDescription = "Settings") }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onAdd,
                icon = { Icon(Icons.Default.Add, contentDescription = "Add alarm") },
                text = { Text("Add alarm") },
            )
        },
    ) { padding ->
        val saved = alarms ?: return@Scaffold
        // The order while an alarm is dragged, and until that is saved.
        var order by remember { mutableStateOf<List<Long>?>(null) }
        val list = order?.let { order -> saved.sortedBy { alarm -> order.indexOf(alarm.id).let { if (it < 0) order.size else it } } } ?: saved
        LaunchedEffect(saved) { if (saved.map { it.id } == order) order = null }

        val listState = rememberLazyListState()
        val dragState = rememberReorderableLazyListState(listState) { from, to ->
            val ids = list.map { it.id }.toMutableList()
            // The other things in the list have no place among the alarms.
            val target = ids.indexOf(to.key)
            if (target >= 0 && ids.remove(from.key)) order = ids.apply { add(target, from.key as Long) }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "next") { Next(list, now) }
            status?.let { status ->
                item(key = "warnings") {
                    Warnings(status, hass.takeIf { list.any { alarm -> alarm.publish } }, onChanged = viewModel::refreshStatus)
                }
            }
            if (list.any { it.publish }) item(key = "hass") { HassWarning(hass, hassStatus, onOpenHass) }
            items(list, key = { it.id }) { alarm ->
                fun move(by: Int): Boolean {
                    val ids = list.map { it.id }
                    val to = ids.indexOf(alarm.id) + by
                    if (to !in ids.indices) return false
                    viewModel.reorder((ids - alarm.id).toMutableList().apply { add(to, alarm.id) })
                    return true
                }
                ReorderableItem(dragState, key = alarm.id) { dragging ->
                    AlarmCard(
                        modifier = Modifier
                            .longPressDraggableHandle(onDragStopped = { order?.let(viewModel::reorder) })
                            .semantics {
                                customActions = listOf(
                                    CustomAccessibilityAction("Move up") { move(-1) },
                                    CustomAccessibilityAction("Move down") { move(1) },
                                )
                            },
                        dragging = dragging,
                        alarm = alarm,
                        now = now,
                        hass = publishState(alarm, list, hass, hassStatus, now)?.let { state ->
                            val entity = alarm.publishedTo(hass)!!
                            Badge(state, entity, failed = !hass.complete || hassStatus[entity]?.error != null)
                        },
                        onClick = { onEdit(alarm.id) },
                        onEnabledChange = { viewModel.setEnabled(alarm, it) },
                        onCancelSnooze = { viewModel.cancelSnooze(alarm) },
                        onSkip = { viewModel.skip(alarm) },
                        onUnskip = { viewModel.unskip(alarm) },
                    )
                }
            }
        }
    }
}

@Composable
private fun Next(alarms: List<Alarm>, now: Long) {
    val next = alarms.mapNotNull { it.ringsAt }.minOrNull()
    Text(
        when {
            alarms.isEmpty() -> "No alarms yet"
            next == null -> "All alarms are off"
            else -> "Next alarm ${untilText(next - now)}"
        },
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.padding(vertical = 8.dp),
    )
}

@Composable
private fun AlarmCard(
    alarm: Alarm,
    now: Long,
    /** Null: it isn't for Home Assistant. */
    hass: Badge?,
    onClick: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
    onCancelSnooze: () -> Unit,
    onSkip: () -> Unit,
    onUnskip: () -> Unit,
    dragging: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val shown = if (alarm.enabled) 1f else 0.6f
    val skipping = alarm.isSkipping(now)
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = if (dragging) 8.dp else 0.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).alpha(shown), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (alarm.label.isNotBlank()) {
                        Text(alarm.label, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(formatTime(context, alarm.hour, alarm.minute), style = MaterialTheme.typography.displaySmall)
                    val next = alarm.nextAt
                    val snoozedUntil = alarm.snoozedUntil
                    Text(
                        when {
                            snoozedUntil != null -> "Snoozed until ${formatTime(context, snoozedUntil)}"
                            next == null -> repeatText(alarm.days)
                            skipping -> "${repeatText(alarm.days)} · ${skipText(alarm.skippedAt!!, next, now)}"
                            else -> "${repeatText(alarm.days)} · ${dayText(next, now)}"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Switch(checked = alarm.enabled, onCheckedChange = onEnabledChange)
                    when {
                        skipping -> TextButton(onClick = onUnskip) { Text("Don't skip") }
                        alarm.enabled && alarm.repeats && !alarm.snoozed -> TextButton(onClick = onSkip) { Text("Skip next") }
                    }
                }
            }
            hass?.let { HassBadge(it, snoozed = alarm.snoozed, Modifier.padding(top = 6.dp).alpha(shown)) }
            if (alarm.snoozed) TextButton(onClick = onCancelSnooze) { Text("Dismiss the snooze") }
        }
    }
}

/** Whether Home Assistant has the time of an alarm, in which sensor, and whether sending it went wrong. */
private data class Badge(val state: PublishState, val entity: String, val failed: Boolean)

/** Marks an alarm that is for Home Assistant: strongly the one whose time it has now. */
@Composable
private fun HassBadge(badge: Badge, snoozed: Boolean, modifier: Modifier = Modifier) {
    val (state, entity, failed) = badge
    val colors = MaterialTheme.colorScheme
    val (background, foreground) = when {
        state == PublishState.SENT -> colors.primary to colors.onPrimary
        // Without an error it is on its way.
        state == PublishState.NOT_YET && failed -> colors.errorContainer to colors.onErrorContainer
        else -> colors.secondaryContainer to colors.onSecondaryContainer
    }
    Surface(modifier, shape = MaterialTheme.shapes.small, color = background, contentColor = foreground) {
        Row(
            Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(Icons.Default.Home, contentDescription = "Home Assistant", Modifier.size(18.dp))
            Column {
                Text(
                    when (state) {
                        PublishState.SENT -> "Next alarm in Home Assistant"
                        PublishState.NOT_YET -> if (failed) "Not in Home Assistant" else "On its way to Home Assistant"
                        PublishState.LATER -> "Home Assistant, after an earlier alarm"
                        PublishState.OFF -> if (snoozed) "Home Assistant, but not the snooze" else "Home Assistant, when it is on"
                    },
                    style = MaterialTheme.typography.labelMedium,
                )
                Text(entity, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Why Home Assistant doesn't have what it should. */
@Composable
private fun HassWarning(config: HassConfig, status: Map<String, HassStatus>, onOpenHass: () -> Unit) {
    val errors = status.values.mapNotNull { it.error }.distinct()
    if (!config.complete) {
        WarningCard(
            "Home Assistant is not set up",
            "An alarm is to be sent to Home Assistant, but the app doesn't know where that is.",
            critical = false,
        ) { TextButton(onClick = onOpenHass) { Text("Set up") } }
    } else if (errors.isNotEmpty()) {
        WarningCard("Home Assistant doesn't have every alarm", errors.joinToString("\n"), critical = false) {
            TextButton(onClick = onOpenHass) { Text("Open") }
        }
    }
}

/** One card per thing that stops an alarm from being heard, seen or sent, each with a fix. */
@Composable
private fun Warnings(status: SystemStatus, hass: HassConfig?, onChanged: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onChanged() }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { onChanged() }

    fun request(name: String) = requestOrOpenSettings(context, activity, name, { permission.launch(it) }, { settings.launch(it) })

    fun open(intent: Intent) = try {
        settings.launch(intent)
    } catch (e: ActivityNotFoundException) {
        settings.launch(appSettingsIntent(context))
    }

    fun open(action: String) = open(Intent(action, "package:${context.packageName}".toUri()))

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!status.exactAlarms) {
            WarningCard("Alarms can be late", "Android doesn't let the app ring at the exact time. Allow \"Alarms & reminders\".") {
                TextButton(onClick = { open(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM) }) { Text("Open") }
            }
        }
        if (!status.notifications) {
            WarningCard("Notifications are off", "An alarm still sounds, but there is no Snooze or Dismiss to be seen until you open the app.") {
                TextButton(onClick = { request(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Allow") }
            }
        } else if (!status.fullScreen) {
            WarningCard("No alarm over the lock screen", "Allow full screen notifications to see Snooze and Dismiss without unlocking the phone.") {
                TextButton(onClick = { open(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT) }) { Text("Open") }
            }
        }
        if (!status.alarmVolumeOn) {
            WarningCard("The alarm volume is off", "Alarms are silent until you turn it up.") {
                TextButton(onClick = {
                    context.getSystemService(AudioManager::class.java)
                        .adjustStreamVolume(AudioManager.STREAM_ALARM, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    onChanged()
                }) { Text("Turn up") }
            }
        }
        if (status.totalSilence) {
            WarningCard("Do not disturb is on total silence", "It silences alarms too. Turn it off, or choose \"Alarms only\".") {
                TextButton(onClick = { open(Intent(Settings.ACTION_SOUND_SETTINGS)) }) { Text("Open") }
            }
        }
        if (status.hibernationEnabled) {
            WarningCard(
                "The app may be paused when unused",
                "Android pauses apps that haven't been opened for a few months, and then no alarm rings. " +
                    "Turn off \"Pause app activity if unused\".",
            ) {
                TextButton(onClick = {
                    // Must be started for result.
                    open(IntentCompat.createManageUnusedAppRestrictionsIntent(context, context.packageName))
                }) { Text("Open") }
            }
        }
        if (!status.ignoringBatteryOptimizations) {
            WarningCard(
                "Battery optimization is on",
                "Some phones stop apps to save battery, and their alarms with them. It also delays what is sent to Home Assistant.",
            ) {
                TextButton(onClick = { open(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) }) { Text("Allow") }
            }
        }
        if (status.localNetwork == false && hass?.url?.let { LocalNetwork.isLocal(it.toString()) } == true) {
            WarningCard(
                "Local network access",
                "Home Assistant is on your home network. Android has to allow the app to reach it.",
                critical = false,
            ) {
                TextButton(onClick = { request(Manifest.permission.ACCESS_LOCAL_NETWORK) }) { Text("Allow") }
            }
        }
    }
}

/**
 * Asks for [permission], or opens the app's settings page when Android won't show the dialog
 * any more (asked before, and denied without "ask again").
 */
private fun requestOrOpenSettings(
    context: Context,
    activity: Activity?,
    permission: String,
    launchRequest: (String) -> Unit,
    launchSettings: (Intent) -> Unit,
) {
    val prefs = context.getSharedPreferences("permission_requests", Context.MODE_PRIVATE)
    val askedBefore = prefs.getBoolean(permission, false)
    val canAsk = activity != null && activity.shouldShowRequestPermissionRationale(permission)
    // Before Android 13 there is no dialog for notifications.
    val noDialog = permission == Manifest.permission.POST_NOTIFICATIONS && android.os.Build.VERSION.SDK_INT < 33
    if (noDialog || askedBefore && !canAsk) {
        launchSettings(appSettingsIntent(context))
    } else {
        prefs.edit { putBoolean(permission, true) }
        launchRequest(permission)
    }
}

private fun appSettingsIntent(context: Context) =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
