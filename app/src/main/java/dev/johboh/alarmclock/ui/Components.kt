package dev.johboh.alarmclock.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.johboh.alarmclock.R
import dev.johboh.alarmclock.hass.PublishState
import dev.johboh.alarmclock.ui.theme.good
import dev.johboh.alarmclock.ui.theme.waiting

/** A problem that stops the alarms from working (or, when not [critical], something beside them), with fixes. */
@Composable
fun WarningCard(
    title: String,
    text: String,
    modifier: Modifier = Modifier,
    critical: Boolean = true,
    actions: @Composable () -> Unit = {},
) {
    val colors = if (critical) {
        CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        )
    } else {
        CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
    Card(modifier = modifier.fillMaxWidth(), colors = colors) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(if (critical) Icons.Default.Warning else Icons.Default.Info, contentDescription = null)
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            Text(text, style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), modifier = Modifier.fillMaxWidth()) {
                actions()
            }
        }
    }
}

/**
 * Marks an alarm that is for Home Assistant. Green: Home Assistant has it as the next alarm. Yellow: it has another
 * time. Red: it could not be asked or set. Grey: the alarm is off, or Home Assistant is not set up.
 */
@Composable
fun HassHouse(state: PublishState, modifier: Modifier = Modifier) = Icon(
    Icons.Default.Home,
    contentDescription = hassText(state),
    tint = when (state) {
        PublishState.SENT -> MaterialTheme.colorScheme.good
        PublishState.NOT_YET, PublishState.LATER -> MaterialTheme.colorScheme.waiting
        PublishState.FAILED -> MaterialTheme.colorScheme.error
        PublishState.NOT_SET_UP, PublishState.OFF -> MaterialTheme.colorScheme.outline
    },
    modifier = modifier,
)

fun hassText(state: PublishState): String = when (state) {
    PublishState.SENT -> "Home Assistant knows about this alarm"
    PublishState.NOT_YET -> "Home Assistant doesn't know about this alarm yet"
    PublishState.LATER -> "Another alarm rings before this one"
    PublishState.FAILED -> "There is a problem with Home Assistant"
    PublishState.NOT_SET_UP -> "Home Assistant is not set up yet"
    PublishState.OFF -> "This alarm is off, so it isn't sent to Home Assistant"
}

/** Copies the name of a sensor, to use it in Home Assistant. */
@Composable
fun CopySensorButton(entity: String) {
    val context = LocalContext.current
    IconButton(onClick = {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Sensor", entity))
        // Newer versions of Android show themselves what was copied.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) Toast.makeText(context, "Copied $entity", Toast.LENGTH_SHORT).show()
    }) {
        Icon(ImageVector.vectorResource(R.drawable.ic_copy), contentDescription = "Copy $entity")
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(top = 16.dp, bottom = 4.dp),
    )
}

/** A whole row that switches something. */
@Composable
fun SwitchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, text: String? = null) {
    Row(
        modifier
            .fillMaxWidth()
            .toggleable(checked, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 56.dp)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            text?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** A whole row that opens something, with what is chosen now. */
@Composable
fun SettingRow(title: String, value: String, icon: ImageVector, onClick: () -> Unit) {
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

/** A row with a list to choose from. */
@Composable
fun <T> ChoiceRow(title: String, value: T, choices: List<T>, text: (T) -> String, onChange: (T) -> Unit) {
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
