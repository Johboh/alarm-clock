package dev.johboh.alarmclock

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.UserManager
import android.util.Log
import androidx.work.Configuration
import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.alarm.AlarmEvents
import dev.johboh.alarmclock.alarm.Alarms
import dev.johboh.alarmclock.alarm.AndroidAlarmScheduler
import dev.johboh.alarmclock.alarm.AppDatabase
import dev.johboh.alarmclock.alarm.nextCheck
import dev.johboh.alarmclock.alarm.upcoming
import dev.johboh.alarmclock.hass.HassClient
import dev.johboh.alarmclock.hass.HassSettings
import dev.johboh.alarmclock.hass.HassSkip
import dev.johboh.alarmclock.hass.HassSync
import dev.johboh.alarmclock.hass.HassWorker
import dev.johboh.alarmclock.ring.RingService
import dev.johboh.alarmclock.ring.SoundStore
import dev.johboh.alarmclock.system.AppSettings
import dev.johboh.alarmclock.system.BackupAgent
import dev.johboh.alarmclock.system.LocalNetwork
import dev.johboh.alarmclock.system.Notifications
import dev.johboh.alarmclock.update.ApkInstaller
import dev.johboh.alarmclock.update.GitHubReleases
import dev.johboh.alarmclock.update.InstalledApp
import dev.johboh.alarmclock.update.Updates
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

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
    private val scheduler = AndroidAlarmScheduler(context)
    val alarms = Alarms(AppDatabase.build(earlyContext).alarmDao(), scheduler, events = this)

    // Below: only once the phone is unlocked.

    val hassSettings by lazy { HassSettings(context) }
    private val hassClient by lazy { HassClient() }
    val hass by lazy {
        HassSync(alarms::all, hassSettings, hassClient, hint = { LocalNetwork.failureHint(context, it.url.toString()) })
    }
    val hassSkip by lazy {
        HassSkip(alarms::all, hassSettings, hassClient, { settings.pressesDoneUntil }, { settings.pressesDoneUntil = it }, ::skipForHass)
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
        settings.pressesDoneUntil = settings.lastRangAt
        try {
            RingService.ring(context, alarm)
        } catch (e: Exception) {
            Log.e("AlarmClock", "Could not ring", e)
            notifications.showCouldNotRing(alarm, e.describe())
        }
    }

    override fun missed(alarm: Alarm, at: Long) = notifications.showMissed(alarm, at)

    /** Tells Android about every alarm again. */
    suspend fun reschedule() {
        val restored = BackupAgent.restored(earlyContext)
        alarms.reschedule(restored.exists())
        restored.delete()
    }

    override suspend fun changed(byUser: Boolean) {
        // Home Assistant is to have what the user has just set, and not to wait for an alarm that rang.
        if (byUser) {
            settings.lastRangAt = 0
            // Nor may Home Assistant skip an alarm that was set after it asked for that.
            settings.pressesDoneUntil = maxOf(settings.pressesDoneUntil, System.currentTimeMillis())
        }
        refresh()
    }

    private suspend fun skipForHass(alarm: Alarm) {
        val at = alarm.ringsAt ?: return
        val skipped = if (alarm.snoozed) alarms.cancelSnooze(alarm.id) else alarms.skip(alarm.id, at)
        if (skipped == null) return
        notifications.clearSnoozed(alarm.id)
        notifications.showSkippedByHass(alarm, at)
    }

    private val unlocked get() = context.getSystemService(UserManager::class.java).isUserUnlocked

    /** Shows and sends what depends on the time, and comes back for the next such moment. */
    private suspend fun refresh() {
        // Whatever is wrong with this, the alarms go on.
        try {
            val all = alarms.all()
            val now = System.currentTimeMillis()
            notifications.showUpcoming(upcoming(all, now))
            scheduler.setCheck(nextCheck(all, now, settings.lastRangAt, askToSkip = unlocked && hassSettings.config.value.skipButton.isNotEmpty()))
            HassWorker.start(context)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("AlarmClock", "Could not show or send the next alarm", e)
        }
    }

    fun setSkipAtOnce(on: Boolean) {
        hassSettings.save(hassSettings.config.value.copy(skipAtOnce = on))
        appScope.launch { changed(byUser = true) }
    }

    /** One of those moments has come. */
    suspend fun check() {
        refresh()
        // While the phone sleeps jobs wait, but for some seconds after this alarm the network can be used.
        if (!unlocked) return
        hassSkip.check()
        if (HassSync.holdFor(settings.lastRangAt, System.currentTimeMillis()) == 0L) hass.sync()
    }
}
