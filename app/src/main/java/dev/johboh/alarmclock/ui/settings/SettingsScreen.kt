package dev.johboh.alarmclock.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.johboh.alarmclock.AppContainer
import dev.johboh.alarmclock.system.DarkMode
import dev.johboh.alarmclock.ui.ChoiceRow
import dev.johboh.alarmclock.ui.SectionTitle
import dev.johboh.alarmclock.ui.SettingRow
import dev.johboh.alarmclock.ui.SwitchRow
import dev.johboh.alarmclock.ui.update.VersionSetting
import dev.johboh.alarmclock.update.GitHubReleases

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(container: AppContainer, onOpenHass: () -> Unit, onOpenLog: () -> Unit, onBack: () -> Unit) {
    val ring by container.settings.ring.collectAsStateWithLifecycle()
    val updateCheck by container.settings.updateCheck.collectAsStateWithLifecycle()
    val betas by container.settings.betas.collectAsStateWithLifecycle()
    val darkMode by container.settings.darkMode.collectAsStateWithLifecycle()
    val hass by container.hassSettings.config.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    var showsSkipped by remember { mutableStateOf(container.notifications.showsSkipped()) }
    // It is changed on a page of Android.
    LifecycleResumeEffect(Unit) {
        showsSkipped = container.notifications.showsSkipped()
        onPauseOrDispose {}
    }
    val hassStatus by container.hassSettings.status.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        ) {
            SectionTitle("When an alarm rings")
            ChoiceRow("How long to snooze", ring.snoozeMinutes, listOf(1, 5, 10, 15, 20, 30), ::minutesText) {
                container.settings.setRing(ring.copy(snoozeMinutes = it))
            }
            ChoiceRow("Stop ringing if nobody answers", ring.silenceAfterMinutes, listOf(1, 5, 10, 20, 30, 60), { "After ${minutesText(it)}" }) {
                container.settings.setRing(ring.copy(silenceAfterMinutes = it))
            }
            SwitchRow(
                "Start quietly and get louder",
                ring.fadeIn,
                { container.settings.setRing(ring.copy(fadeIn = it)) },
                text = "The alarm starts at a low volume and reaches full volume after half a minute.",
            )
            SwitchRow(
                "Also use the phone's speaker when headphones are connected",
                ring.alsoSpeaker,
                { container.settings.setRing(ring.copy(alsoSpeaker = it)) },
                text = "You will hear the alarm even if you aren't wearing your headphones. When this is off, the alarm only plays in " +
                    "the headphones or the Bluetooth speaker that is connected.",
            )
            SwitchRow(
                "Vibrate when an alarm rings",
                ring.vibrate,
                { container.settings.setRing(ring.copy(vibrate = it)) },
                text = "This applies to all alarms, except those where you have chosen something else.",
            )
            SwitchRow(
                "Show the alarm on the lock screen",
                ring.onLockScreen,
                { container.settings.setRing(ring.copy(onLockScreen = it)) },
                text = "The alarm fills the whole screen, even when the phone is locked. When this is off, the screen of a locked phone " +
                    "stays dark and there is only a notification, where you can still snooze or dismiss the alarm.",
            )

            SectionTitle("Home Assistant")
            SettingRow(
                "Connection and sensors",
                when {
                    !hass.complete -> "Not set up yet"
                    else -> hassStatus.values.firstNotNullOfOrNull { it.error } ?: "${hass.url} · ${hass.entityId}"
                },
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                onOpenHass,
            )
            SettingRow(
                "Notify me when Home Assistant skips an alarm",
                (if (showsSkipped) "On" else "Off") + ". You can change this in Android's notification settings.",
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
            ) { context.startActivity(container.notifications.skippedSettings()) }

            SectionTitle("About the app")
            SettingRow(
                "Log",
                "See what your alarms have done, and what was sent to Home Assistant",
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                onOpenLog,
            )
            ChoiceRow("Dark mode", darkMode, DarkMode.entries, ::darkModeText, container.settings::setDarkMode)
            VersionSetting(container.updates)
            if (container.updates.supported) {
                ChoiceRow("Which versions to install", betas, listOf(false, true), ::versionsText) {
                    if (it != betas) {
                        container.settings.setBetas(it)
                        container.updates.channelChanged()
                    }
                }
            }
            SwitchRow("Check for updates when the app opens", updateCheck, container.settings::setUpdateCheck)
            SettingRow("See the project on GitHub", GitHubReleases.PROJECT.removePrefix("https://"), Icons.AutoMirrored.Filled.KeyboardArrowRight) {
                try {
                    uriHandler.openUri(GitHubReleases.PROJECT)
                } catch (_: IllegalArgumentException) {
                    // No browser: the address is there to read.
                }
            }
        }
    }
}

private fun darkModeText(mode: DarkMode) = when (mode) {
    DarkMode.AS_PHONE -> "Same as the phone"
    DarkMode.ON -> "Always on"
    DarkMode.OFF -> "Always off"
}

private fun versionsText(betas: Boolean) = if (betas) "Beta: also new changes that are not released yet" else "Stable: only released versions"

private fun minutesText(minutes: Int) = if (minutes == 1) "1 minute" else "$minutes minutes"
