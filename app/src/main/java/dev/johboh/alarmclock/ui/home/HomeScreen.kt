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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.johboh.alarmclock.BuildConfig
import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.alarm.skippedTimes
import dev.johboh.alarmclock.hass.HassConfig
import dev.johboh.alarmclock.hass.PublishState
import dev.johboh.alarmclock.hass.publishErrors
import dev.johboh.alarmclock.hass.publishState
import dev.johboh.alarmclock.hass.whileRinging
import dev.johboh.alarmclock.other.of
import dev.johboh.alarmclock.system.LocalNetwork
import dev.johboh.alarmclock.system.SystemStatus
import dev.johboh.alarmclock.ui.HassHouse
import dev.johboh.alarmclock.ui.WarningCard
import dev.johboh.alarmclock.ui.dayText
import dev.johboh.alarmclock.ui.formatTime
import dev.johboh.alarmclock.ui.inSentence
import dev.johboh.alarmclock.ui.nextText
import dev.johboh.alarmclock.ui.repeatText
import dev.johboh.alarmclock.ui.untilText
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onAdd: () -> Unit, onEdit: (Long) -> Unit, onOpenSettings: () -> Unit, onOpenHass: () -> Unit, onOpenLog: (Long) -> Unit) {
    val context = LocalContext.current
    val viewModel = viewModel { HomeViewModel(context.applicationContext as Application) }
    val alarms by viewModel.alarms.collectAsStateWithLifecycle()
    val now by viewModel.now.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val hass by viewModel.hass.collectAsStateWithLifecycle()
    val hassStatus by viewModel.hassStatus.collectAsStateWithLifecycle()
    val ringing by viewModel.ringing.collectAsStateWithLifecycle()
    val others by viewModel.others.collectAsStateWithLifecycle()
    val appsWithAlarms by viewModel.appsWithAlarms.collectAsStateWithLifecycle()
    val otherApps by viewModel.otherApps.collectAsStateWithLifecycle()

    LifecycleResumeEffect(Unit) {
        viewModel.refreshStatus()
        onPauseOrDispose { }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("HAlarm Clock") },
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
        val forHass = list.map { it.whileRinging(ringing) }
        val othersForHass = others.of(otherApps)
        val usesHass = list.any { it.publish } || othersForHass.isNotEmpty() || appsWithAlarms.any { it in otherApps }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "next") { Next(list, now) }
            status?.let { status ->
                item(key = "warnings") {
                    Warnings(status, hass.takeIf { usesHass }, onChanged = viewModel::refreshStatus)
                }
            }
            val errors = publishErrors(forHass, hass, hassStatus, othersForHass)
            // An empty one would take up space.
            if (usesHass && (!hass.complete || errors.isNotEmpty())) item(key = "hass") { HassWarning(hass, errors, onOpenHass) }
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
                        hass = publishState(alarm.whileRinging(ringing), forHass, hass, hassStatus, othersForHass),
                        onClick = { onEdit(alarm.id) },
                        onEnabledChange = { viewModel.setEnabled(alarm, it) },
                        onCancelSnooze = { viewModel.cancelSnooze(alarm) },
                        onSkip = { viewModel.skip(alarm) },
                        onUnskip = { viewModel.unskip(alarm, it) },
                        onOpenLog = { onOpenLog(alarm.id) },
                    )
                }
            }
            // One that rings now is still among them for a moment.
            val coming = others.filter { it.at > now }
            // Then the apps that have none now: they keep their place, and their house.
            val apps = coming.map { it.app to it } + (appsWithAlarms - coming.map { it.app }.toSet()).map { it to null }
            if (apps.isNotEmpty()) item(key = "others") { OthersTitle() }
            items(apps, key = { (app, _) -> "other $app" }) { (app, alarm) ->
                OtherAlarmCard(
                    alarm = alarm,
                    name = remember(app) { viewModel.nameOf(app) },
                    icon = remember(app) { viewModel.iconOf(app) },
                    now = now,
                    hass = when {
                        app !in otherApps -> null
                        alarm == null -> PublishState.OFF
                        else -> publishState(alarm, forHass, hass, hassStatus, othersForHass)
                    },
                    onClick = { viewModel.open(app, alarm) },
                    onHassChange = { viewModel.setOtherForHass(app, it) },
                )
            }
        }
    }
}

@Composable
private fun Next(alarms: List<Alarm>, now: Long) {
    val next = alarms.mapNotNull { it.ringsAt }.minOrNull()
    Text(
        when {
            alarms.isEmpty() -> "You have no alarms yet"
            next == null -> "All your alarms are off"
            else -> "Your next alarm rings ${untilText(next - now)}"
        },
        // Where it needs two lines, they are about as long.
        style = MaterialTheme.typography.titleLarge.copy(lineBreak = LineBreak.Heading),
        modifier = Modifier.padding(vertical = 8.dp),
    )
}

@Composable
private fun AlarmCard(
    alarm: Alarm,
    now: Long,
    /** Null: it isn't for Home Assistant. */
    hass: PublishState?,
    onClick: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
    onCancelSnooze: () -> Unit,
    onSkip: () -> Unit,
    onUnskip: (Long) -> Unit,
    onOpenLog: () -> Unit,
    dragging: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val shown = if (alarm.enabled) 1f else 0.6f
    val skipped = alarm.skippedTimes(after = now)
    /** What is skipped before it rings again, and what after that. */
    val (before, later) = skipped.partition { it < (alarm.nextAt ?: 0) }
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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(formatTime(context, alarm.hour, alarm.minute), style = MaterialTheme.typography.displaySmall)
                        hass?.let { IconButton(onClick = onOpenLog) { HassHouse(it) } }
                    }
                    val next = alarm.nextAt
                    val snoozedUntil = alarm.snoozedUntil
                    Text(
                        when {
                            snoozedUntil != null -> "Snoozed until ${formatTime(context, snoozedUntil)}"
                            next == null -> repeatText(alarm.days)
                            else -> "${repeatText(alarm.days)} · ${nextText(next, skipped, now)}"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Switch(checked = alarm.enabled, onCheckedChange = onEnabledChange)
                    when {
                        before.isNotEmpty() -> TextButton(onClick = { onUnskip(before.first()) }) { Text("Don't skip") }
                        alarm.enabled && alarm.repeats && !alarm.snoozed -> TextButton(onClick = onSkip) { Text("Skip next time") }
                    }
                }
            }
            for (at in later) TextButton(onClick = { onUnskip(at) }) { Text("Don't skip ${inSentence(dayText(at, now))}") }
            if (alarm.snoozed) TextButton(onClick = onCancelSnooze) { Text("Dismiss this alarm") }
        }
    }
}

/** Why Home Assistant doesn't have what it should. */
@Composable
private fun HassWarning(config: HassConfig, errors: List<String>, onOpenHass: () -> Unit) {
    if (!config.complete) {
        WarningCard(
            "Home Assistant is not set up yet",
            "You have an alarm that Home Assistant should know about, but the app doesn't know how to reach it.",
            critical = false,
        ) { TextButton(onClick = onOpenHass) { Text("Set up") } }
    } else if (errors.isNotEmpty()) {
        WarningCard("Home Assistant doesn't know about all your alarms", errors.joinToString("\n"), critical = false) {
            TextButton(onClick = onOpenHass) { Text("Open settings") }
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
            WarningCard("Your alarms may ring too late", "Android doesn't let the app ring at the exact time. To fix this, allow \"Alarms & reminders\".") {
                TextButton(onClick = { open(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM) }) { Text("Open settings") }
            }
        }
        if (!status.notifications) {
            WarningCard("Notifications are turned off", "You will still hear your alarms, but you have to open the app to snooze or dismiss them.") {
                TextButton(onClick = { request(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Allow") }
            }
        } else if (!status.fullScreen) {
            WarningCard("Alarms can't be shown on the lock screen", "Allow full screen notifications for the app. If you don't want to see your alarms there, you can turn that off in the settings.") {
                TextButton(onClick = { open(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT) }) { Text("Open settings") }
            }
        }
        if (!status.alarmVolumeOn) {
            WarningCard("The alarm volume is turned all the way down", "You won't hear your alarms until you turn it up.") {
                TextButton(onClick = {
                    context.getSystemService(AudioManager::class.java)
                        .adjustStreamVolume(AudioManager.STREAM_ALARM, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    onChanged()
                }) { Text("Turn it up") }
            }
        }
        if (status.totalSilence) {
            WarningCard("Do not disturb is blocking your alarms", "It is set to total silence, so you won't hear your alarms. Turn it off, or choose \"Alarms only\".") {
                TextButton(onClick = { open(Intent(Settings.ACTION_SOUND_SETTINGS)) }) { Text("Open settings") }
            }
        }
        if (status.hibernationEnabled) {
            WarningCard(
                "Android may pause the app",
                "If you don't open the app for a few months, Android pauses it and your alarms stop ringing. " +
                    "To prevent that, turn off \"Pause app activity if unused\".",
            ) {
                TextButton(onClick = {
                    // Must be started for result.
                    open(IntentCompat.createManageUnusedAppRestrictionsIntent(context, context.packageName))
                }) { Text("Open settings") }
            }
        }
        if (!status.ignoringBatteryOptimizations) {
            WarningCard(
                "Android may stop the app to save battery",
                "On some phones that stops the alarms too, and Home Assistant can be told too late. " + if (BuildConfig.UPDATES_ITSELF) {
                    "Allow the app to run in the background to prevent that."
                } else {
                    "To prevent that, find HAlarm Clock in Android's list of all apps and turn off battery optimization for it."
                },
            ) {
                if (BuildConfig.UPDATES_ITSELF) {
                    TextButton(onClick = { open(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) }) { Text("Allow") }
                } else {
                    // Google Play doesn't want alarm clocks to ask directly.
                    TextButton(onClick = { open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }) { Text("Open settings") }
                }
            }
        }
        if (status.localNetwork == false && hass?.url?.let { LocalNetwork.isLocal(it.toString()) } == true) {
            WarningCard(
                "The app can't reach your home network",
                "That is where your Home Assistant is, and Android needs your permission before the app can connect to it.",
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
