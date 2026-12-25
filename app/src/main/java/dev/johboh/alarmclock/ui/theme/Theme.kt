package dev.johboh.alarmclock.ui.theme

import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext

private val light = lightColorScheme(
    primary = Color(0xFF3F4FA6),
    primaryContainer = Color(0xFFDEE0FF),
    onPrimaryContainer = Color(0xFF00105C),
    secondary = Color(0xFF5A5D72),
    secondaryContainer = Color(0xFFDFE1F9),
    onSecondaryContainer = Color(0xFF171B2C),
)

private val dark = darkColorScheme(
    primary = Color(0xFFBAC3FF),
    onPrimary = Color(0xFF08218A),
    primaryContainer = Color(0xFF27378D),
    onPrimaryContainer = Color(0xFFDEE0FF),
    secondary = Color(0xFFC3C5DD),
    secondaryContainer = Color(0xFF434659),
    onSecondaryContainer = Color(0xFFDFE1F9),
)

/** All is well, and not quite. A Material theme has a colour for errors only. */
val ColorScheme.good: Color get() = if (isDark) Color(0xFF7FD68B) else Color(0xFF1B7A34)
val ColorScheme.waiting: Color get() = if (isDark) Color(0xFFF2C94C) else Color(0xFFA87900)

private val ColorScheme.isDark get() = surface.luminance() < 0.5f

/** The wallpaper's colours from Android 12, the app's own on Android 11. */
@Composable
fun AlarmClockTheme(dark: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dynamic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val colors = when {
        dynamic && dark -> dynamicDarkColorScheme(context)
        dynamic -> dynamicLightColorScheme(context)
        dark -> dev.johboh.alarmclock.ui.theme.dark
        else -> light
    }
    MaterialTheme(colorScheme = colors, content = content)
}
