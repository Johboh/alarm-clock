package dev.johboh.alarmclock.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.johboh.alarmclock.AppContainer
import dev.johboh.alarmclock.BuildConfig
import dev.johboh.alarmclock.R
import dev.johboh.alarmclock.system.DarkMode
import dev.johboh.alarmclock.system.RingSettings
import dev.johboh.alarmclock.ui.update.UpdatesGroup
import dev.johboh.alarmclock.update.GitHubReleases

/** The settings: what there is, each with what it is set to now. */
@Composable
fun SettingsScreen(
    container: AppContainer,
    onOpenRing: () -> Unit,
    onOpenHass: () -> Unit,
    onOpenLog: () -> Unit,
    onOpenAbout: () -> Unit,
    onBack: () -> Unit,
) {
    val ring by container.settings.ring.collectAsStateWithLifecycle()
    val darkMode by container.settings.darkMode.collectAsStateWithLifecycle()
    val hass by container.hassSettings.config.collectAsStateWithLifecycle()
    val hassStatus by container.hassSettings.status.collectAsStateWithLifecycle()
    val updates by container.updates.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showsSkipped by remember { mutableStateOf(container.notifications.showsSkipped()) }
    // It is changed on a page of Android.
    LifecycleResumeEffect(Unit) {
        showsSkipped = container.notifications.showsSkipped()
        onPauseOrDispose {}
    }

    SettingsScaffold("Settings", onBack) {
        SettingsGroup("Alarms") {
            SettingsLink("When an alarm rings", ringText(ring), onOpenRing, ImageVector.vectorResource(R.drawable.ic_alarm))
        }
        SettingsGroup("Home Assistant") {
            val error = if (hass.complete) hassStatus.values.firstNotNullOfOrNull { it.error } else null
            SettingsLink(
                "Connection and sensors",
                if (hass.complete) error ?: "${hass.url} · ${hass.entityId}" else "Not set up yet",
                onOpenHass,
                Icons.Outlined.Home,
                error = error != null,
            )
            SettingsLink(
                "Notify me when Home Assistant skips an alarm",
                (if (showsSkipped) "On" else "Off") + ". You can change this in Android's notification settings.",
                onClick = { context.startActivity(container.notifications.skippedSettings()) },
                icon = Icons.Outlined.Notifications,
            )
        }
        SettingsGroup("HAlarm Clock") {
            SettingsChoice(
                "Dark mode",
                darkMode,
                DarkMode.entries,
                ::darkModeText,
                container.settings::setDarkMode,
                ImageVector.vectorResource(R.drawable.ic_dark_mode),
            )
            SettingsLink("Log", "What your alarms have done, and what was sent to Home Assistant", onOpenLog, Icons.AutoMirrored.Outlined.List)
            SettingsLink(
                aboutTitle,
                updates.available?.let { "Version ${it.versionName} is available" } ?: "Version ${container.updates.currentVersion}",
                onOpenAbout,
                Icons.Outlined.Info,
            )
        }
    }
}

/** How every alarm rings. */
@Composable
fun RingSettingsScreen(container: AppContainer, onBack: () -> Unit) {
    val ring by container.settings.ring.collectAsStateWithLifecycle()
    val set = container.settings::setRing
    SettingsScaffold("When an alarm rings", onBack) {
        SettingsGroup("Snooze and stop") {
            SettingsChoice("How long to snooze", ring.snoozeMinutes, listOf(1, 5, 10, 15, 20, 30), ::minutesText, { set(ring.copy(snoozeMinutes = it)) })
            SettingsChoice(
                "Stop ringing if nobody answers",
                ring.silenceAfterMinutes,
                listOf(1, 5, 10, 20, 30, 60),
                { "After ${minutesText(it)}" },
                { set(ring.copy(silenceAfterMinutes = it)) },
            )
        }
        SettingsGroup("Sound and vibration") {
            SettingsSwitch(
                "Start quietly and get louder",
                "The alarm starts at a low volume and reaches full volume after half a minute.",
                ring.fadeIn,
                { set(ring.copy(fadeIn = it)) },
            )
            SettingsSwitch(
                "Also use the phone's speaker when headphones are connected",
                "You will hear the alarm even if you aren't wearing your headphones. When this is off, the alarm only plays in " +
                    "the headphones or the Bluetooth speaker that is connected.",
                ring.alsoSpeaker,
                { set(ring.copy(alsoSpeaker = it)) },
            )
            SettingsSwitch(
                "Vibrate when an alarm rings",
                "This applies to all alarms, except those where you have chosen something else.",
                ring.vibrate,
                { set(ring.copy(vibrate = it)) },
            )
        }
        SettingsGroup("Lock screen") {
            SettingsSwitch(
                "Show the alarm on the lock screen",
                "The alarm fills the whole screen, even when the phone is locked. When this is off, the screen of a locked phone " +
                    "stays dark and there is only a notification, where you can still snooze or dismiss the alarm.",
                ring.onLockScreen,
                { set(ring.copy(onLockScreen = it)) },
            )
        }
    }
}

private val aboutTitle = if (BuildConfig.UPDATES_ITSELF) "About and updates" else "About"

/** The version, updates, and where the app comes from. */
@Composable
fun AboutScreen(container: AppContainer, onBack: () -> Unit) {
    val betas by container.settings.betas.collectAsStateWithLifecycle()
    val updateCheck by container.settings.updateCheck.collectAsStateWithLifecycle()
    SettingsScaffold(aboutTitle, onBack) {
        UpdatesGroup(
            container.updates,
            betas,
            onBetas = {
                container.settings.setBetas(it)
                container.updates.channelChanged()
            },
            updateCheck,
            container.settings::setUpdateCheck,
        )
        SettingsGroup("On GitHub") {
            SettingsWebLink("See the project on GitHub", GitHubReleases.PROJECT)
            SettingsWebLink("Privacy policy", GitHubReleases.PRIVACY)
        }
    }
}

/** "Snoozes for 10 minutes, starts quietly and vibrates" */
internal fun ringText(ring: RingSettings): String {
    val parts = listOfNotNull(
        "Snoozes for ${minutesText(ring.snoozeMinutes)}",
        "starts quietly".takeIf { ring.fadeIn },
        "vibrates".takeIf { ring.vibrate },
    )
    return if (parts.size == 1) parts.single() else parts.dropLast(1).joinToString() + " and " + parts.last()
}

private fun darkModeText(mode: DarkMode) = when (mode) {
    DarkMode.AS_PHONE -> "Same as the phone"
    DarkMode.ON -> "Always on"
    DarkMode.OFF -> "Always off"
}

private fun minutesText(minutes: Int) = if (minutes == 1) "1 minute" else "$minutes minutes"
