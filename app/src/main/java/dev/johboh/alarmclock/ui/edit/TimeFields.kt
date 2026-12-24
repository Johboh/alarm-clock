package dev.johboh.alarmclock.ui.edit

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** Whether [text] can be typed for a number in [range] of at most two digits: "1" on the way to "12", but never "75". */
internal fun canType(text: String, range: IntRange): Boolean =
    text.length <= 2 && text.all { it in '0'..'9' } && (text.length < 2 || text.toInt() in range)

/** Whether nothing more can follow [text]: two digits, or one that no number in [range] of two digits starts with. */
internal fun isFull(text: String, range: IntRange): Boolean =
    text.length == 2 || text.length == 1 && text != "0" && text.toInt() * 10 > range.last

internal fun to12Hour(hour: Int): Int = (hour + 11) % 12 + 1

internal fun to24Hour(hour: Int, pm: Boolean): Int = hour % 12 + if (pm) 12 else 0

/**
 * The time as two numbers to type. Material's TimeInput goes to the minutes when the hour is tapped, and
 * the wrong one is changed.
 */
@Composable
fun TimeFields(hour: Int, minute: Int, is24Hour: Boolean, onChange: (hour: Int, minute: Int) -> Unit) {
    val hourFocus = remember { FocusRequester() }
    val minuteFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { hourFocus.requestFocus() }
    val pm = hour >= 12

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        NumberField(
            label = "Hour",
            value = if (is24Hour) hour else to12Hour(hour),
            range = if (is24Hour) 0..23 else 1..12,
            onChange = { onChange(if (is24Hour) it else to24Hour(it, pm), minute) },
            onFull = { minuteFocus.requestFocus() },
            focus = hourFocus,
            imeAction = ImeAction.Next,
        )
        Text(":", style = MaterialTheme.typography.displayMedium)
        NumberField(
            label = "Minute",
            value = minute,
            range = 0..59,
            onChange = { onChange(hour, it) },
            onFull = {},
            focus = minuteFocus,
            imeAction = ImeAction.Done,
        )
        if (!is24Hour) {
            Column {
                FilterChip(selected = !pm, onClick = { onChange(to24Hour(to12Hour(hour), pm = false), minute) }, label = { Text("AM") })
                FilterChip(selected = pm, onClick = { onChange(to24Hour(to12Hour(hour), pm = true), minute) }, label = { Text("PM") })
            }
        }
    }
}

/** Empty when chosen, with the old number behind it, so that there is nothing to erase first. */
@Composable
private fun NumberField(
    label: String,
    value: Int,
    range: IntRange,
    onChange: (Int) -> Unit,
    onFull: () -> Unit,
    focus: FocusRequester,
    imeAction: ImeAction,
) {
    var focused by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf("") }
    val style = MaterialTheme.typography.displayMedium.copy(textAlign = TextAlign.Center)
    val shown = value.toString().padStart(2, '0')

    OutlinedTextField(
        value = if (focused) typed else shown,
        onValueChange = { text ->
            if (!focused || text == typed || !canType(text, range)) return@OutlinedTextField
            val added = text.length > typed.length
            typed = text
            text.toIntOrNull()?.takeIf { it in range }?.let(onChange)
            if (added && isFull(text, range)) onFull()
        },
        label = { Text(label) },
        placeholder = { Text(shown, style = style, modifier = Modifier.width(80.dp).alpha(0.4f)) },
        textStyle = style,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = imeAction),
        modifier = Modifier
            .width(112.dp)
            .focusRequester(focus)
            .onFocusChanged {
                if (it.isFocused != focused) typed = ""
                focused = it.isFocused
            },
    )
}
