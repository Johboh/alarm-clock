package dev.johboh.alarmclock

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import androidx.work.Configuration
import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.alarm.AlarmEvents
import dev.johboh.alarmclock.alarm.Alarms
import dev.johboh.alarmclock.alarm.AndroidAlarmScheduler
import dev.johboh.alarmclock.alarm.AppDatabase
import dev.johboh.alarmclock.hass.HassClient
import dev.johboh.alarmclock.hass.HassSettings
import dev.johboh.alarmclock.hass.HassSync
import dev.johboh.alarmclock.hass.HassWorker
import dev.johboh.alarmclock.ring.RingService
import dev.johboh.alarmclock.ring.SoundStore
import dev.johboh.alarmclock.system.AppSettings
import dev.johboh.alarmclock.system.LocalNetwork
import dev.johboh.alarmclock.system.Notifications
import dev.johboh.alarmclock.update.ApkInstaller
import dev.johboh.alarmclock.update.GitHubReleases
import dev.johboh.alarmclock.update.InstalledApp
import dev.johboh.alarmclock.update.Updates
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Also starts before the phone is unlocked, when only the device-protected storage can be read. */
class AlarmClockApp : Application(), Configuration.Provider {

    lateinit var container: AppContainer
        private set

    /** WorkManager starts when it is first used, not with the app: see the manifest. */
    override val workManagerConfiguration = Configuration.Builder().build()

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.notifications.createChannels()
    }
}

/** The app's single instances, created once per process. */
class AppContainer(private val context: Context) : AlarmEvents {
    /** For work that must outlive a screen or a receiver's onReceive(). */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** What an alarm needs to ring is kept here, readable before the phone is unlocked. */
    private val earlyContext = context.createDeviceProtectedStorageContext()

    val settings = AppSettings(earlyContext)
    val sounds = SoundStore(earlyContext)
    val notifications = Notifications(context)
    val alarms = Alarms(AppDatabase.build(earlyContext).alarmDao(), AndroidAlarmScheduler(context), events = this)

    // Below: only once the phone is unlocked.

    val hassSettings by lazy { HassSettings(context) }
    val hass by lazy {
        HassSync(alarms::all, hassSettings, HassClient(), hint = { LocalNetwork.failureHint(context, it.url.toString()) })
    }

    val updates by lazy {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val debug = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        Updates(
            app = InstalledApp(context.packageName, info.longVersionCode, info.versionName.orEmpty()),
            releases = GitHubReleases(),
            // A debug build is an app of its own, which a release can't replace.
            installer = if (debug) null else ApkInstaller(context),
            scope = appScope,
            log = { Log.i("AlarmClock", "Updates: $it") },
            mayLook = { settings.updateCheck.value },
        )
    }

    override fun ring(alarm: Alarm) {
        settings.lastRangAt = System.currentTimeMillis()
        try {
            RingService.ring(context, alarm)
        } catch (e: Exception) {
            Log.e("AlarmClock", "Could not ring", e)
            notifications.showCouldNotRing(alarm, e.describe())
        }
    }

    override fun missed(alarm: Alarm, at: Long) = notifications.showMissed(alarm, at)

    override fun changed() {
        try {
            HassWorker.start(context)
        } catch (e: Exception) {
            // Whatever is wrong with this, the alarms go on.
            Log.e("AlarmClock", "Could not start sending to Home Assistant", e)
        }
    }
}
