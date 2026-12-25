package dev.johboh.alarmclock.ui

import android.app.UiModeManager
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import dev.johboh.alarmclock.container
import dev.johboh.alarmclock.ring.RingActivity
import dev.johboh.alarmclock.ring.RingService
import dev.johboh.alarmclock.system.DarkMode
import dev.johboh.alarmclock.ui.edit.EditScreen
import dev.johboh.alarmclock.ui.home.HomeScreen
import dev.johboh.alarmclock.ui.log.LogScreen
import dev.johboh.alarmclock.ui.settings.AboutScreen
import dev.johboh.alarmclock.ui.settings.HassScreen
import dev.johboh.alarmclock.ui.settings.RingSettingsScreen
import dev.johboh.alarmclock.ui.settings.SettingsScreen
import dev.johboh.alarmclock.ui.theme.AlarmClockTheme
import dev.johboh.alarmclock.ui.update.UpdateDialog
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable
private object HomeRoute

/** [id] 0 is a new alarm. */
@Serializable
private data class EditRoute(val id: Long = 0)

@Serializable
private object SettingsRoute

@Serializable
private object RingSettingsRoute

@Serializable
private object AboutRoute

@Serializable
private object HassRoute

/** [alarm] is the one whose house was tapped, or 0. */
@Serializable
private data class LogRoute(val alarm: Long = 0)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = container
        if (savedInstanceState == null) {
            // No alarm is being edited yet.
            container.appScope.launch { container.sounds.clean(container.alarms.all()) }
        }
        setContent {
            val darkMode by container.settings.darkMode.collectAsStateWithLifecycle()
            val dark = when (darkMode) {
                DarkMode.AS_PHONE -> isSystemInDarkTheme()
                DarkMode.ON -> true
                DarkMode.OFF -> false
            }
            // The clock and the icons of the phone's own bars have to be readable on it.
            LaunchedEffect(dark) {
                val bars = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                enableEdgeToEdge(bars, bars)
            }
            LaunchedEffect(darkMode) { tellAndroid(darkMode) }
            AlarmClockTheme(dark) {
                val nav = rememberNavController()
                NavHost(nav, startDestination = HomeRoute) {
                    composable<HomeRoute> {
                        HomeScreen(
                            onAdd = { nav.navigate(EditRoute()) },
                            onEdit = { nav.navigate(EditRoute(it)) },
                            onOpenSettings = { nav.navigate(SettingsRoute) },
                            onOpenHass = { nav.navigate(HassRoute) },
                            onOpenLog = { nav.navigate(LogRoute(it)) },
                        )
                    }
                    composable<EditRoute> { entry ->
                        EditScreen(
                            id = entry.toRoute<EditRoute>().id,
                            onOpenHass = { nav.navigate(HassRoute) },
                            onDone = { nav.popBackStack(HomeRoute, inclusive = false) },
                        )
                    }
                    composable<SettingsRoute> {
                        SettingsScreen(
                            container,
                            onOpenRing = { nav.navigate(RingSettingsRoute) },
                            onOpenHass = { nav.navigate(HassRoute) },
                            onOpenLog = { nav.navigate(LogRoute()) },
                            onOpenAbout = { nav.navigate(AboutRoute) },
                            onBack = { nav.popBackStack() },
                        )
                    }
                    composable<RingSettingsRoute> { RingSettingsScreen(container, onBack = { nav.popBackStack() }) }
                    composable<AboutRoute> { AboutScreen(container, onBack = { nav.popBackStack() }) }
                    composable<LogRoute> { entry ->
                        LogScreen(
                            alarmId = entry.toRoute<LogRoute>().alarm,
                            onOpenHass = { nav.navigate(HassRoute) },
                            onBack = { nav.popBackStack() },
                        )
                    }
                    composable<HassRoute> { HassScreen(onBack = { nav.popBackStack() }) }
                }
                UpdateDialog(container.updates)

                // With the app open Android shows only the notification, or nothing if those are off.
                val ringing by RingService.ringing.collectAsStateWithLifecycle()
                LaunchedEffect(ringing != null) {
                    if (ringing != null) startActivity(Intent(this@MainActivity, RingActivity::class.java))
                }
            }
        }
    }

    /** For the empty window that Android 12 and later show while the app starts. Android remembers it. */
    private fun tellAndroid(mode: DarkMode) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        getSystemService(UiModeManager::class.java).setApplicationNightMode(
            when (mode) {
                DarkMode.AS_PHONE -> UiModeManager.MODE_NIGHT_AUTO
                DarkMode.ON -> UiModeManager.MODE_NIGHT_YES
                DarkMode.OFF -> UiModeManager.MODE_NIGHT_NO
            },
        )
    }

    override fun onStart() {
        super.onStart()
        val container = container
        container.appScope.launch { container.opened() }
        container.updates.opened()
    }
}
