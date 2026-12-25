package dev.johboh.alarmclock.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.johboh.alarmclock.AppContainer
import dev.johboh.alarmclock.system.DarkMode
import dev.johboh.alarmclock.ui.SectionTitle
import dev.johboh.alarmclock.ui.SwitchRow
import dev.johboh.alarmclock.ui.update.VersionSetting
import dev.johboh.alarmclock.update.GitHubReleases

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(container: AppContainer, onOpenHass: () -> Unit, onOpenLog: () -> Unit, onBack: () -> Unit) {
    val ring by container.settings.ring.collectAsStateWithLifecycle()
    val updateCheck by container.settings.updateCheck.collectAsStateWithLifecycle()
    val darkMode by container.settings.darkMode.collectAsStateWithLifecycle()
    val hass by container.hassSettings.config.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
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
            SectionTitle("All alarms")
            ChoiceRow("Snooze for", ring.snoozeMinutes, listOf(1, 5, 10, 15, 20, 30), ::minutesText) {
                container.settings.setRing(ring.copy(snoozeMinutes = it))
            }
            ChoiceRow("Stop an unanswered alarm after", ring.silenceAfterMinutes, listOf(1, 5, 10, 20, 30, 60), ::minutesText) {
                container.settings.setRing(ring.copy(silenceAfterMinutes = it))
            }
            SwitchRow(
                "Start quietly",
                ring.fadeIn,
                { container.settings.setRing(ring.copy(fadeIn = it)) },
                text = "Low at first, full volume after half a minute. Off: full volume at once.",
            )

            SectionTitle("Home Assistant")
            SettingRow(
                "Address, token and sensor",
                when {
                    !hass.complete -> "Not set up"
                    else -> hassStatus.values.firstNotNullOfOrNull { it.error } ?: "${hass.url} · ${hass.entityId}"
                },
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                onOpenHass,
            )

            SectionTitle("App")
            SettingRow(
                "Log",
                "What the alarms did, and the contact with Home Assistant",
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                onOpenLog,
            )
            ChoiceRow("Dark mode", darkMode, DarkMode.entries, ::darkModeText, container.settings::setDarkMode)
            VersionSetting(container.updates)
            SwitchRow("Check for updates when the app opens", updateCheck, container.settings::setUpdateCheck)
            SettingRow("Alarm Clock on GitHub", GitHubReleases.PROJECT.removePrefix("https://"), Icons.AutoMirrored.Filled.KeyboardArrowRight) {
                try {
                    uriHandler.openUri(GitHubReleases.PROJECT)
                } catch (_: IllegalArgumentException) {
                    // No browser: the address is there to read.
                }
            }
        }
    }
}

@Composable
private fun SettingRow(title: String, value: String, icon: ImageVector, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 56.dp).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(icon, contentDescription = null)
    }
}

@Composable
private fun <T> ChoiceRow(title: String, value: T, choices: List<T>, text: (T) -> String, onChange: (T) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        SettingRow(title, text(value), Icons.Default.ArrowDropDown) { menu = true }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            for (choice in choices) {
                DropdownMenuItem(text = { Text(text(choice)) }, onClick = {
                    menu = false
                    onChange(choice)
                })
            }
        }
    }
}

private fun darkModeText(mode: DarkMode) = when (mode) {
    DarkMode.AS_PHONE -> "As the phone"
    DarkMode.ON -> "On"
    DarkMode.OFF -> "Off"
}

private fun minutesText(minutes: Int) = if (minutes == 1) "1 minute" else "$minutes minutes"
