package dev.johboh.alarmclock.ui.home

import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import dev.johboh.alarmclock.hass.PublishState
import dev.johboh.alarmclock.other.OtherAlarm
import dev.johboh.alarmclock.ui.HassHouse
import dev.johboh.alarmclock.ui.dayText
import dev.johboh.alarmclock.ui.formatTime

/** Between the alarms of this app and those of the others. */
@Composable
fun OthersTitle() {
    Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        HorizontalDivider(Modifier.padding(bottom = 12.dp))
        Text("Alarms from other apps", style = MaterialTheme.typography.titleMedium)
        Text(
            "Android only shows the next alarm on your phone, so there may be more. Tap a house if Home Assistant should know about the " +
                "alarms from that app.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Another app and its alarm. That can be looked at there, but not changed here. */
@Composable
fun OtherAlarmCard(
    /** Null: it had one, but not now, as far as is known. */
    alarm: OtherAlarm?,
    name: String,
    icon: Drawable?,
    now: Long,
    /** Null: it isn't for Home Assistant. */
    hass: PublishState?,
    onClick: () -> Unit,
    onHassChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    OutlinedCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            icon?.let {
                val image = remember(it) { it.toBitmap(ICON_PX, ICON_PX).asImageBitmap() }
                Image(image, contentDescription = null, modifier = Modifier.size(40.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (alarm == null) {
                    // There can be one after the next alarm of the phone, which Android doesn't show.
                    Text(
                        "No known alarm right now",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(formatTime(context, alarm.at), style = MaterialTheme.typography.headlineSmall)
                    Text(
                        dayText(alarm.at, now) + if (alarm.isNext) "" else ", if it is still on",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            IconToggleButton(checked = hass != null, onCheckedChange = onHassChange) {
                if (hass != null) {
                    HassHouse(hass)
                } else {
                    Icon(Icons.Outlined.Home, contentDescription = "Home Assistant doesn't know about this alarm", tint = MaterialTheme.colorScheme.outline)
                }
            }
        }
    }
}

private const val ICON_PX = 144
