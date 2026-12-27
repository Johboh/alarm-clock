package dev.johboh.alarmclock.ui.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.johboh.alarmclock.BuildConfig
import dev.johboh.alarmclock.ui.settings.SettingsGroup
import dev.johboh.alarmclock.ui.settings.SettingsNote
import dev.johboh.alarmclock.ui.settings.SettingsRadio
import dev.johboh.alarmclock.ui.settings.SettingsSwitch
import dev.johboh.alarmclock.update.ReleaseNote
import dev.johboh.alarmclock.update.Updates

/** "HAlarm Clock x is available", with what is new: Update or Later. Shown over any screen. */
@Composable
fun UpdateDialog(updates: Updates) {
    val state by updates.state.collectAsStateWithLifecycle()
    val release = state.available?.takeIf { state.prompt } ?: return
    val downloading = state.progress != null
    AlertDialog(
        onDismissRequest = updates::dismiss,
        title = { Text("Update available") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("HAlarm Clock ${release.versionName} is available. You have ${updates.currentVersion}.")
                if (release.isBeta) Text("This is a beta, with changes that are not released yet. You can't go back to an older version.")
                if (release.changes.isNotEmpty()) WhatsNew(release.changes)
                Text(
                    "The app closes while it updates. You keep all your alarms, and they will still ring.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                state.progress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
                state.status?.takeUnless { it.startsWith("Version ") }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(onClick = updates::install, enabled = !downloading) { Text("Update") } },
        dismissButton = { if (!downloading) TextButton(onClick = updates::dismiss) { Text("Later") } },
    )
}

/** What changed since the installed version: one line each, newest first, the first few. */
@Composable
private fun WhatsNew(changes: List<ReleaseNote>) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("What's new", style = MaterialTheme.typography.titleSmall)
        changes.take(MAX_CHANGES_SHOWN).forEach { change ->
            Row {
                Text("•  ", style = MaterialTheme.typography.bodyMedium)
                Text(change.note, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (changes.size > MAX_CHANGES_SHOWN) {
            Text(
                "and ${changes.size - MAX_CHANGES_SHOWN} more",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private const val MAX_CHANGES_SHOWN = 8

/** The version, which versions to install, and whether and when to look for them. */
@Composable
fun UpdatesGroup(updates: Updates, betas: Boolean, onBetas: (Boolean) -> Unit, checkOnOpen: Boolean, onCheckOnOpen: (Boolean) -> Unit) =
    SettingsGroup(if (BuildConfig.UPDATES_ITSELF) "Updates" else "Version") {
        val state by updates.state.collectAsStateWithLifecycle()
        Text(
            "HAlarm Clock ${updates.currentVersion}",
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
        )
        if (!updates.supported) {
            SettingsNote(if (BuildConfig.UPDATES_ITSELF) "Only the released app can update itself." else "Google Play updates the app.")
            return@SettingsGroup
        }
        SettingsNote("Which versions to install")
        val idle = state.progress == null
        SettingsRadio("Stable", "Only released versions. For most people.", selected = !betas, enabled = idle) { if (betas) onBetas(false) }
        SettingsRadio(
            "Beta",
            "Also new changes that are not released yet. You can't go back to an older version.",
            selected = betas,
            enabled = idle,
        ) { if (!betas) onBetas(true) }
        SettingsNote(state.status ?: "Updates are downloaded from GitHub.")
        state.progress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) }
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = updates::checkNow, enabled = !state.checking && idle) { Text("Check for updates") }
            if (state.available != null) Button(onClick = updates::showPrompt, enabled = idle) { Text("Update") }
        }
        SettingsSwitch(
            "Check for updates when the app opens",
            "At most once an hour. When this is off, the app only checks when you tap the button above.",
            checkOnOpen,
            onCheckOnOpen,
        )
    }
