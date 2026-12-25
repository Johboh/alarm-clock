package dev.johboh.alarmclock.other

import dev.johboh.alarmclock.hass.HassSync
import dev.johboh.alarmclock.log.Logger
import dev.johboh.alarmclock.log.logTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

/** What Android says is the next alarm of the phone: when it rings, and the package of the [app] that set it, which can be this one. */
data class NextAlarm(val app: String, val at: Long)

/** An alarm that another app has set. */
@Serializable
data class OtherAlarm(
    /** Its package, or [UNNAMED]. */
    val app: String,
    /** When it rings, in epoch milliseconds. */
    val at: Long,
    /** It is the next alarm of the phone. If not, Android doesn't show it any more, and it can have been changed since it did. */
    val isNext: Boolean = true,
    /** In which start of the phone it was last seen, see [OtherState.boot]. */
    val boot: Int = 0,
) {
    companion object {
        /** Android doesn't say which app it is: one that is neither named nor described under "queries" in the manifest. */
        const val UNNAMED = ""
    }
}

@Serializable
data class OtherState(
    /** In the order they ring, one for each app. For a moment also one that has just begun to ring. */
    val alarms: List<OtherAlarm> = emptyList(),
    /** Every app that was seen with an alarm. Not the [OtherAlarm.UNNAMED]. */
    val apps: Set<String> = emptySet(),
    /** The start of the phone this is about, counted by Android. */
    val boot: Int = 0,
    /** From when on that start is over, and what Android shows can be relied on. */
    val settledAt: Long = 0,
)

interface OtherStore {
    var state: OtherState
}

/**
 * The alarms of the other apps on the phone, as far as they can be known. Android only shows one alarm, the next of all
 * apps, and an alarm of this app or a third one hides those after it. So this remembers what it has seen, until it is
 * clear that it is gone.
 */
class OtherAlarms(
    private val store: OtherStore,
    private val next: () -> NextAlarm?,
    private val ownApp: String,
    /** How often the phone was started. */
    private val boot: () -> Int,
    /** For the log. */
    private val nameOf: (String) -> String = { it },
    private val log: Logger = Logger.NONE,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val _alarms = MutableStateFlow(store.state.alarms)
    val alarms: StateFlow<List<OtherAlarm>> = _alarms.asStateFlow()

    private val _apps = MutableStateFlow(store.state.apps)

    /** The apps that have, or once had, an alarm. */
    val apps: StateFlow<Set<String>> = _apps.asStateFlow()

    /** Asks Android what is next. Returns whether that is news about another app. */
    @Synchronized
    fun look(): Boolean {
        val now = now()
        val before = store.state
        val started = if (boot() == before.boot) before else before.copy(boot = boot(), settledAt = now + SETTLE_MS)
        // Not if the clock was set back in the meantime.
        val settling = started.settledAt - now in 1..SETTLE_MS
        val alarms = otherAlarms(before.alarms, next(), ownApp, now, started.boot, settling)
        val after = started.copy(alarms = alarms, apps = before.apps + alarms.map { it.app } - OtherAlarm.UNNAMED)
        if (after == before) return false
        store.state = after
        _alarms.value = alarms
        _apps.value = after.apps
        logChanges(before.alarms, alarms, now)
        return alarms != before.alarms
    }

    /** When to look again, although Android says nothing, because of the alarms of [apps]. */
    fun checks(apps: Set<String>): List<Long> {
        val state = store.state
        if (state.alarms.isEmpty()) return emptyList()
        return state.alarms.of(apps).map { it.at + HassSync.HOLD_MS } + state.settledAt
    }

    private fun logChanges(before: List<OtherAlarm>, after: List<OtherAlarm>, now: Long) {
        fun List<OtherAlarm>.has(alarm: OtherAlarm) = any { it.app == alarm.app && it.at == alarm.at }
        for (alarm in after) if (!before.has(alarm)) log.info("${name(alarm)} has an alarm at ${logTime(alarm.at)}")
        for (alarm in before) if (!after.has(alarm) && alarm.at > now) log.info("${name(alarm)} has no alarm at ${logTime(alarm.at)} any more")
    }

    private fun name(alarm: OtherAlarm) =
        if (alarm.app == OtherAlarm.UNNAMED) "An app that Android doesn't name" else "${nameOf(alarm.app)} (${alarm.app})"

    companion object {
        /** After a start of the phone the other apps need some time to set their alarms again. */
        const val SETTLE_MS = 3 * 60 * 1000L
    }
}

/** Those that belong to one of [apps]. */
fun List<OtherAlarm>.of(apps: Set<String>): List<OtherAlarm> = filter { it.app in apps }

/**
 * The alarms of the other apps, after Android said that [next] is next. While it is [settling] after start [boot] of the
 * phone, that an alarm from before it isn't shown means nothing.
 *
 * Of each app it is the one that was seen last. If an app has several, the later ones can't be told from an earlier
 * time of the same alarm, and they are seen in their turn.
 */
fun otherAlarms(before: List<OtherAlarm>, next: NextAlarm?, ownApp: String, now: Long, boot: Int, settling: Boolean): List<OtherAlarm> {
    val seen = next?.takeIf { it.app != ownApp && it.at > now }
    val kept = before.filter { alarm ->
        when {
            // It rings. Home Assistant keeps its time for a moment, see HOLD_MS.
            alarm.at <= now -> now - alarm.at < HassSync.HOLD_MS
            alarm.app == seen?.app -> false
            settling && alarm.boot != boot -> true
            // With this one still set, Android would have shown it.
            else -> next != null && alarm.at >= next.at
        }
    }
    return (kept.map { it.copy(isNext = false) } + listOfNotNull(seen?.let { OtherAlarm(it.app, it.at, boot = boot) })).sortedBy { it.at }
}
