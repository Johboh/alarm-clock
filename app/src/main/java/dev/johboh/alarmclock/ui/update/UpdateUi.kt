package dev.johboh.alarmclock.ui.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.johboh.alarmclock.update.ReleaseNote
import dev.johboh.alarmclock.update.Updates

/** "Alarm Clock x is available", with what is new: Update or Later. Shown over any screen. */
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
                Text("Alarm Clock ${release.versionName} is available. You have ${updates.currentVersion}.")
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

/** The version, and one button: Check for updates, or Update when there is one. */
@Composable
fun VersionSetting(updates: Updates, modifier: Modifier = Modifier) {
    val state by updates.state.collectAsStateWithLifecycle()
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text("Version ${updates.currentVersion}", style = MaterialTheme.typography.bodyLarge)
            Text(
                if (updates.supported) state.status ?: "Updates are downloaded from GitHub" else "Only the released app can update itself",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        when {
            !updates.supported -> {}
            state.available != null -> Button(onClick = updates::showPrompt, enabled = state.progress == null) { Text("Update") }
            else -> OutlinedButton(onClick = updates::checkNow, enabled = !state.checking) { Text("Check for updates") }
        }
    }
}
