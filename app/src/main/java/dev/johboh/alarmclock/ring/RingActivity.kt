package dev.johboh.alarmclock.ring

import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.container
import dev.johboh.alarmclock.ui.formatTime
import dev.johboh.alarmclock.ui.theme.AlarmClockTheme
import kotlinx.coroutines.delay

/** The whole screen while an alarm rings, over the lock screen too unless the user turned that off. Closes when it stops. */
class RingActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The page is always dark, so the icons in the bars are light.
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val settings = container.settings.value
        setShowWhenLocked(settings.onLockScreen)
        setTurnScreenOn(settings.onLockScreen)
        setContent {
            AlarmClockTheme(dark = true) {
                val ringing by RingService.ringing.collectAsStateWithLifecycle()
                // Kept while the screen closes.
                var shown by remember { mutableStateOf(ringing) }
                LaunchedEffect(ringing) {
                    if (ringing == null) finish() else shown = ringing
                }
                RingScreen(
                    alarm = shown,
                    snoozeMinutes = settings.snoozeMinutes,
                    onSnooze = { startService(RingService.intent(this, RingService.ACTION_SNOOZE)) },
                    onDismiss = { startService(RingService.intent(this, RingService.ACTION_DISMISS)) },
                )
            }
        }
    }
}

@Composable
private fun RingScreen(alarm: Alarm?, snoozeMinutes: Int, onSnooze: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(60_000 - now % 60_000)
        }
    }
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                Modifier.fillMaxWidth().weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
            ) {
                Text(
                    formatTime(context, now),
                    autoSize = TextAutoSize.StepBased(minFontSize = 24.sp, maxFontSize = 76.sp),
                    style = MaterialTheme.typography.displayLarge.copy(lineHeight = TextUnit.Unspecified),
                    maxLines = 1,
                    softWrap = false,
                )
                alarm?.label?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Column(
                Modifier.widthIn(max = 480.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                FilledTonalButton(onClick = onSnooze, modifier = Modifier.fillMaxWidth().height(88.dp)) {
                    Text(if (snoozeMinutes == 1) "Snooze for 1 minute" else "Snooze for $snoozeMinutes minutes", style = MaterialTheme.typography.titleLarge)
                }
                Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth().height(88.dp)) {
                    Text("Dismiss", style = MaterialTheme.typography.titleLarge)
                }
            }
        }
    }
}
