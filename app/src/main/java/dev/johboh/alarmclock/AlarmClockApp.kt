package dev.johboh.alarmclock

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.UserManager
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
import dev.johboh.alarmclock.log.EventLog
import dev.johboh.alarmclock.log.LogDatabase
import dev.johboh.alarmclock.log.error
import dev.johboh.alarmclock.ring.RingService
import dev.johboh.alarmclock.ring.SoundStore
import dev.johboh.alarmclock.system.AppSettings
import dev.johboh.alarmclock.system.BackupAgent
import dev.johboh.alarmclock.system.LocalNetwork
import dev.johboh.alarmclock.system.Notifications
import dev.johboh.alarmclock.system.ProcessExits
import dev.johboh.alarmclock.system.SystemStatus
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
        container.logExits()
    }
}

/** The app's single instances, created once per process. */
class AppContainer(private val context: Context) : AlarmEvents {
    /** For work that must outlive a screen or a receiver's onReceive(). */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** What an alarm needs to ring is kept here, readable before the phone is unlocked. */
    private val earlyContext = context.createDeviceProtectedStorageContext()

    val log = EventLog(LogDatabase.build(earlyContext).logDao(), appScope)
    val settings = AppSettings(earlyContext)
    val sounds = SoundStore(earlyContext)
    val notifications = Notifications(context)
    private val scheduler = AndroidAlarmScheduler(context, log.alarms)
    val alarms = Alarms(AppDatabase.build(earlyContext).alarmDao(), scheduler, events = this, log.alarms)

    // Below: only once the phone is unlocked.

    val hassSettings by lazy { HassSettings(context) }
    private val hassClient by lazy { HassClient() }
    val hass by lazy {
        HassSync(
            alarms::all,
            hassSettings,
            hassClient,
            log.hass,
            connection = { LocalNetwork.connection(context) },
            hint = { LocalNetwork.failureHint(context, it.url.toString()) },
        )
    }
    val hassSkip by lazy {
        HassSkip(
            alarms::all,
            hassSettings,
            hassClient,
            doneUntil = { settings.pressesDoneUntil },
            setDoneUntil = { settings.pressesDoneUntil = it },
            skip = ::skipForHass,
            log.hass,
        )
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
            log = { log.app.info("Updates: $it") },
            mayLook = { settings.updateCheck.value },
        )
    }

    override fun ring(alarm: Alarm) {
        settings.lastRangAt = System.currentTimeMillis()
        settings.pressesDoneUntil = settings.lastRangAt
        try {
            RingService.ring(context, alarm)
        } catch (e: Exception) {
            log.alarms.error("${alarm.logName}: could not ring", e)
            notifications.showCouldNotRing(alarm, e.describe())
        }
    }

    override fun missed(alarm: Alarm, at: Long) = notifications.showMissed(alarm, at)

    /** The app was opened: Android forgets the alarms of an app that was force-stopped, until then. */
    suspend fun opened() {
        log.app.info("The app was opened")
        reschedule()
        if (!unlocked) return
        // Before the button, as the list shows what comes of it.
        syncHass()
        hassSkip.check()
    }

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

    fun logExits() {
        appScope.launch {
            try {
                ProcessExits.logNew(context, settings, log.app)
            } catch (e: Exception) {
                log.app.error("Could not find out why the app ended before", e)
            }
        }
    }

    /** What the log says now about [SystemStatus.problems]. */
    private var loggedProblems = emptyList<String>()

    fun logProblems(status: SystemStatus) {
        val problems = status.problems()
        if (problems == loggedProblems) return
        loggedProblems = problems
        if (problems.isEmpty()) log.app.info("Nothing stands in the way of the alarms any more") else log.app.warn("In the way of the alarms: ${problems.joinToString()}")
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
            log.app.error("Could not show or send the next alarm", e)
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
        syncHass()
    }

    private suspend fun syncHass() {
        if (HassSync.holdFor(settings.lastRangAt, System.currentTimeMillis()) == 0L) hass.sync()
    }
}
