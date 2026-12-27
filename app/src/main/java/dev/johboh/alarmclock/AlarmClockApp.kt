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
import dev.johboh.alarmclock.hass.HassCheck
import dev.johboh.alarmclock.hass.HassClient
import dev.johboh.alarmclock.hass.HassConfig
import dev.johboh.alarmclock.hass.HassNetwork
import dev.johboh.alarmclock.hass.HassResult
import dev.johboh.alarmclock.hass.HassSent
import dev.johboh.alarmclock.hass.HassSettings
import dev.johboh.alarmclock.hass.HassSkip
import dev.johboh.alarmclock.hass.HassSkipped
import dev.johboh.alarmclock.hass.HassSync
import dev.johboh.alarmclock.hass.HassWorker
import dev.johboh.alarmclock.hass.test
import dev.johboh.alarmclock.hass.whileRinging
import dev.johboh.alarmclock.log.EventLog
import dev.johboh.alarmclock.log.LogDatabase
import dev.johboh.alarmclock.log.error
import dev.johboh.alarmclock.other.OtherAlarm
import dev.johboh.alarmclock.other.OtherAlarms
import dev.johboh.alarmclock.other.OtherApps
import dev.johboh.alarmclock.other.OtherPrefs
import dev.johboh.alarmclock.other.of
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

    val otherApps = OtherApps(context)
    val others = OtherAlarms(OtherPrefs(earlyContext), otherApps::nextAlarm, context.packageName, otherApps::bootCount, otherApps::name, log.alarms)

    // Below: only once the phone is unlocked, except to note a skip in hassSkipped.

    val hassSettings by lazy { HassSettings(context) }
    private val hassClient by lazy { HassClient() }
    val hass by lazy {
        HassSync(
            alarms = { alarms.all().map { it.whileRinging(settings.ringing.value) } },
            hassSettings,
            hassClient,
            log.hass,
            connection = { LocalNetwork.connection(context) },
            hint = { LocalNetwork.failureHint(context, it.url.toString()) },
            others = ::othersForHass,
        )
    }
    val hassSkip by lazy {
        HassSkip(
            alarms::all,
            hassSettings,
            hassClient,
            handled = { settings.skipHandled },
            setHandled = { settings.skipHandled = it },
            skip = ::skipForHass,
            cancelSnooze = ::cancelSnoozeForHass,
            log.hass,
            others = ::othersForHass,
        )
    }

    val hassSkipped by lazy {
        HassSkipped(
            alarms::all,
            config = { hassSettings.config.value },
            hassClient,
            report = { settings.skipReport },
            setReport = { settings.skipReport = it },
            log.hass,
        )
    }

    private val hassNetwork by lazy { HassNetwork(context, log.hass) }

    val updates by lazy {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val debug = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        Updates(
            app = InstalledApp(context.packageName, info.longVersionCode, info.versionName.orEmpty()),
            releases = GitHubReleases(),
            // A debug build is an app of its own, which a release can't replace. Google Play updates the one from there.
            installer = if (debug || !BuildConfig.UPDATES_ITSELF) null else ApkInstaller(context),
            scope = appScope,
            log = { log.app.info("Updates: $it") },
            mayLook = { settings.updateCheck.value },
            wantsBeta = { settings.betas.value },
        )
    }

    /** Whether an alarm has rung since the app was started. If not, [AppSettings.ringing] is from before that. */
    @Volatile private var hasRung = false

    override fun ring(alarm: Alarm) {
        settings.lastRangAt = System.currentTimeMillis()
        ringingStarted(alarm)
        try {
            RingService.ring(context, alarm)
        } catch (e: Exception) {
            settings.setRinging(null)
            log.alarms.error("${alarm.logName}: could not ring", e)
            notifications.showCouldNotRing(alarm, e.describe())
        }
    }

    /** Also when Android starts the ringing again after it ended the app. */
    fun ringingStarted(alarm: Alarm) {
        hasRung = true
        settings.setRinging(alarm)
    }

    /** Somebody snoozed or dismissed [alarm], or nobody did in time. Home Assistant gets the time of what rings next. */
    suspend fun ringingEnded(alarm: Alarm) {
        // Another one can have taken over.
        if (settings.ringing.value == alarm) settings.setRinging(null)
        refresh()
        if (unlocked) syncHass()
    }

    /** The phone was restarted, or the app updated. Goes on where that interrupted it. */
    suspend fun restarted() {
        // It wasn't the user who ended this ringing.
        settings.ringing.value?.takeIf { !hasRung }?.let { alarm ->
            settings.setRinging(null)
            alarms.ringAgain(alarm)
        }
        reschedule()
        // Android has removed the notifications.
        alarms.all().filter { it.snoozed }.forEach(notifications::showSnoozed)
    }

    override fun missed(alarm: Alarm, at: Long) = notifications.showMissed(alarm, at)

    override fun skipped(alarm: Alarm, at: Long) = hassSkipped.skipped(alarm, at)

    override fun unskipped(alarm: Alarm, at: Long) = hassSkipped.unskipped(alarm, at)

    /** The app was opened: Android forgets the alarms of an app that was force-stopped, until then. */
    suspend fun opened() {
        log.app.info("The app was opened")
        // The user has stopped the app while an alarm rang.
        if (!hasRung) settings.setRinging(null)
        reschedule()
        if (!unlocked) return
        // First, as the list shows what comes of it.
        syncHass()
        hassSkip.check()
    }

    /** Tells Android about every alarm again. */
    suspend fun reschedule() {
        val restored = BackupAgent.restored(earlyContext)
        alarms.reschedule(restored.exists())
        restored.delete()
    }

    /** Android has another next alarm. Only of interest here if it has to do with another app. */
    suspend fun nextAlarmChanged() {
        if (!others.look()) return
        refresh()
        if (unlocked) syncHass()
    }

    /** From now on Home Assistant is to know about the alarms of [app], or not any more. */
    suspend fun setOtherForHass(app: String, on: Boolean) {
        settings.setOtherApps(if (on) settings.otherApps.value + app else settings.otherApps.value - app)
        log.hass.info("${otherApps.name(app)}: Home Assistant is ${if (on) "" else "not "}told about its alarms from now on")
        changed(byUser = true)
    }

    private fun othersForHass(): List<OtherAlarm> = others.alarms.value.of(settings.otherApps.value)

    override suspend fun changed(byUser: Boolean) {
        // Home Assistant is to have what the user has just set, and not to wait for an alarm that rang.
        if (byUser) settings.lastRangAt = 0
        refresh()
    }

    /** The user has saved another connection to Home Assistant, or none. */
    suspend fun connectionSaved() {
        changed(byUser = true)
        if (!unlocked) return
        syncHass()
        // Before the next alarm.
        hassSkip.check()
    }

    /** Tries [config] without saving it. */
    suspend fun testConnection(config: HassConfig): HassCheck {
        val check = hassClient.test(config, alarms.all())
        val failed = check.result as? HassResult.Failed
        val connection = LocalNetwork.connection(context)
        if (failed == null) {
            log.hass.info("Test of ${config.url}: works ($connection)")
            return check
        }
        val hint = if (failed.retry) LocalNetwork.failureHint(context, config.url.toString()) else null
        val message = failed.message + (hint?.let { ". $it" } ?: "")
        log.hass.warn("Test of ${config.url}: $message ($connection)")
        return check.copy(result = failed.copy(message = message))
    }

    private suspend fun skipForHass(alarm: Alarm, at: Long) {
        if (alarms.skip(alarm.id, at) != null) notifications.showSkippedByHass(alarm, at)
    }

    private suspend fun cancelSnoozeForHass(alarm: Alarm) {
        if (alarms.cancelSnooze(alarm.id) == null) return
        notifications.clearSnoozed(alarm.id)
        notifications.showSnoozeEndedByHass(alarm)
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
            // Before the phone is unlocked the other apps haven't set their alarms.
            if (unlocked) others.look()
            val all = alarms.all()
            val now = System.currentTimeMillis()
            notifications.showUpcoming(upcoming(all, now))
            val askToSkip = unlocked && hassSettings.config.value.let { it.complete && it.skipEntityId.isNotEmpty() }
            scheduler.setCheck(nextCheck(all, now, settings.lastRangAt, askToSkip, others.checks(settings.otherApps.value)))
            HassWorker.start(context)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.app.error("Could not show or send the next alarm", e)
        }
    }

    /** One of those moments has come. */
    suspend fun check() {
        refresh()
        // While the phone sleeps jobs wait, but for some seconds after this alarm the network can be used.
        if (!unlocked) return
        hassSkip.check()
        syncHass()
    }

    /** The phone has a new connection, of the kind [transport], and Home Assistant couldn't be reached before that. */
    suspend fun networkChanged(transport: Int) {
        if (!unlocked) return
        hassNetwork.settle(transport)
        log.hass.info("The phone has another connection (${LocalNetwork.connection(context)}). Tries again")
        // If this fails too, it may not have been ready, such as a VPN that has to connect again: the next tries come soon.
        if (syncHass()?.waiting != false) HassWorker.start(context)
    }

    /** Null if it is too early for that, see [HassSync.HOLD_MS]. */
    private suspend fun syncHass(): HassSent? {
        if (HassSync.holdFor(settings.lastRangAt, System.currentTimeMillis()) != 0L) return null
        return sendToHass()
    }

    /** Sends everything that Home Assistant doesn't have yet. What is left waits for [HassWorker], or for another connection. */
    suspend fun sendToHass(): HassSent {
        val sent = HassSent(hass.sync(), hassSkipped.send())
        if (sent.waiting) hassNetwork.awaitChange() else hassNetwork.stop()
        return sent
    }
}
