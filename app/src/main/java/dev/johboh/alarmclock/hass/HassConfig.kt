package dev.johboh.alarmclock.hass

import android.content.Context
import androidx.core.content.edit
import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.other.OtherAlarm
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class HassConfig(
    /** As typed, see [url]. */
    val address: String = "",
    /** A long-lived access token. */
    val token: String = "",
    /** The date and time helper for every alarm that has none of its own. */
    val entityId: String = DEFAULT_ENTITY,
    /** The date and time helper that Home Assistant sets to the alarm to skip, see [HassSkip]. Empty: there is none. */
    val skipEntityId: String = DEFAULT_SKIP_ENTITY,
    /** The date and time helper that the app sets to an alarm that is skipped, see [HassSkipped]. Empty: there is none. */
    val skippedEntityId: String = DEFAULT_SKIPPED_ENTITY,
) {
    val complete: Boolean get() = address.isNotBlank() && token.isNotBlank() && isEntity(entityId)

    /** There is no connection, and none is wanted. */
    val isEmpty: Boolean get() = address.isBlank() && token.isBlank()

    /** Why it can't be used like this, for the user, or null. */
    val mistake: String? get() = when {
        !isEntity(entityId) || !skippingOk -> "One of the sensors isn't right yet"
        isEmpty -> null
        address.isBlank() -> "The address is missing"
        url == null -> "The address doesn't look like one"
        token.isBlank() -> "The access token is missing"
        else -> null
    }

    /** Whether the helpers for skipping are right: none, or one that isn't used for anything else. */
    val skippingOk: Boolean get() = listOf(skipEntityId, skippedEntityId).filter { it.isNotEmpty() }
        .let { ids -> ids.all(::isEntity) && ids.distinct().size == ids.size && entityId !in ids }

    /** The helpers that have the time of the next alarm. */
    fun nextEntities(alarms: List<Alarm>): Set<String> = alarms.mapNotNull { it.publishedTo(this) }.toSet() + entityId

    /**
     * The address of Home Assistant, or null if [address] can't be one. Without http:// or https:// it is
     * http, on Home Assistant's own port 8123 unless another is given.
     */
    val url: HttpUrl? get() {
        val typed = address.trim().trimEnd('/')
        // Half typed: "http://", "ha.lan:".
        if (typed.isEmpty() || typed.endsWith(':') || typed.any { it.isWhitespace() }) return null
        if ("://" in typed) return typed.toHttpUrlOrNull()?.takeIf { it.host.isNotEmpty() }
        val plain = "http://$typed".toHttpUrlOrNull() ?: return null
        val hasPort = Regex(""":\d+$""").containsMatchIn(typed.substringBefore('/').substringAfterLast(']'))
        return if (hasPort) plain else plain.newBuilder().port(DEFAULT_PORT).build()
    }

    companion object {
        const val DEFAULT_ENTITY = "input_datetime.next_alarm"
        const val DEFAULT_SKIP_ENTITY = "input_datetime.skip_alarm_at"
        const val DEFAULT_SKIPPED_ENTITY = "input_datetime.skipped_alarm"
        const val DEFAULT_PORT = 8123
        private const val DOMAIN = "input_datetime."

        fun isEntity(id: String): Boolean = Regex("""input_datetime\.[a-z0-9_]+""").matches(id)

        /** Why [id] can't be the full name of a date and time sensor, for the user, or null if it can. */
        fun entityMistake(id: String, example: String = DEFAULT_ENTITY): String? = when {
            isEntity(id) -> null
            '.' !in id || id == DOMAIN -> "Fill in the full name of the sensor, for example $example"
            !id.startsWith(DOMAIN) -> "This is another type of sensor. It has to be a date and time sensor, for example $example"
            else -> "After \"$DOMAIN\" there can only be small letters (a to z), numbers and _"
        }
    }
}

/** What one helper in Home Assistant has, as far as the app knows. */
@Serializable
data class HassStatus(
    /** The time it has, in epoch seconds ([NO_ALARM] when there is none), or null if that is not known. */
    val sent: Long? = null,
    /** When Home Assistant said so last, in epoch milliseconds. */
    val sentAt: Long? = null,
    /** Why it could not be asked or set the last time. */
    val error: String? = null,
)

/**
 * What is sent when no alarm is on: one second into 1970. An input_datetime can't be empty, and at 0 it would look
 * as if it was never set.
 */
const val NO_ALARM = 1L

/** The helper that gets the time of this alarm, or null if none does. */
fun Alarm.publishedTo(config: HassConfig): String? = if (publish) entityId.ifBlank { config.entityId } else null

/** The time to publish for this alarm, in epoch milliseconds: when it really rings next, so also the end of a snooze. */
private val Alarm.publishedTime: Long? get() = if (enabled) ringsAt else null

/**
 * This alarm as Home Assistant is to see it. While it is the [ringing] one, it still has the time at which it began
 * to ring, although what is stored is its next day already.
 */
fun Alarm.whileRinging(ringing: Alarm?): Alarm =
    if (ringing == null || ringing.id != id) this else copy(enabled = true, nextAt = ringing.ringsAt, snoozedUntil = null)

/**
 * The time each helper should have, in epoch seconds: that of the first of its alarms. Those in [known] that
 * no alarm uses any more are to have none, or they would keep a time at which nothing rings. [others] are the alarms
 * of other apps that Home Assistant is to know about: they are for the helper in the settings.
 */
fun timesToPublish(alarms: List<Alarm>, config: HassConfig, known: Set<String> = emptySet(), others: List<OtherAlarm> = emptyList()): Map<String, Long> {
    val published = alarms.filter { it.publish }.map { it.publishedTo(config)!! to it.publishedTime } + others.map { config.entityId to it.at }
    val times = published.groupBy({ it.first }, { it.second })
    return (times.keys + known).associateWith { entity -> times[entity].orEmpty().filterNotNull().minOrNull()?.div(1000) ?: NO_ALARM }
}

/** What to tell the user about one alarm and Home Assistant. */
enum class PublishState {
    /** This is the next alarm, and Home Assistant has its time. */
    SENT,

    /** This is the next alarm, but Home Assistant has another time: it gets this one soon. */
    NOT_YET,

    /** Another alarm with the same helper rings first. */
    LATER,

    /** The last contact with Home Assistant went wrong, so nobody knows what it has now. */
    FAILED,

    /** The app doesn't know how to reach Home Assistant, and hasn't tried. */
    NOT_SET_UP,

    /** The alarm is off. */
    OFF,
}

/** Null when the alarm is not for Home Assistant. */
fun publishState(
    alarm: Alarm,
    alarms: List<Alarm>,
    config: HassConfig,
    status: Map<String, HassStatus>,
    others: List<OtherAlarm> = emptyList(),
): PublishState? {
    val entity = alarm.publishedTo(config) ?: return null
    return publishState(alarm.publishedTime ?: return PublishState.OFF, entity, alarms, config, status, others)
}

/** The same for an alarm of another app, which is one of [others]. */
fun publishState(
    alarm: OtherAlarm,
    alarms: List<Alarm>,
    config: HassConfig,
    status: Map<String, HassStatus>,
    others: List<OtherAlarm>,
): PublishState = publishState(alarm.at, config.entityId, alarms, config, status, others)

private fun publishState(
    at: Long,
    entity: String,
    alarms: List<Alarm>,
    config: HassConfig,
    status: Map<String, HassStatus>,
    others: List<OtherAlarm>,
): PublishState {
    val time = at / 1000
    return when {
        !config.complete -> PublishState.NOT_SET_UP
        status[entity]?.error != null -> PublishState.FAILED
        time != timesToPublish(alarms, config, others = others)[entity] -> PublishState.LATER
        time == status[entity]?.sent -> PublishState.SENT
        else -> PublishState.NOT_YET
    }
}

/** What went wrong with helpers that don't have the time they should have. */
fun publishErrors(
    alarms: List<Alarm>,
    config: HassConfig,
    status: Map<String, HassStatus>,
    others: List<OtherAlarm> = emptyList(),
): List<String> {
    val times = timesToPublish(alarms, config, others = others)
    return status.filter { (entity, has) -> has.sent != (times[entity] ?: NO_ALARM) }.mapNotNull { it.value.error }.distinct()
}

interface HassStore {
    val config: StateFlow<HassConfig>

    /** By helper. */
    val status: StateFlow<Map<String, HassStatus>>

    fun save(config: HassConfig)
    fun setStatus(status: Map<String, HassStatus>)
}

/** In the storage that is locked until the phone is unlocked, as the token can control the whole home. */
class HassSettings(context: Context) : HassStore {
    private val prefs = context.getSharedPreferences("home_assistant", Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(
        HassConfig(
            address = prefs.getString("address", null).orEmpty(),
            token = prefs.getString("token", null).orEmpty(),
            entityId = prefs.getString("entity_id", null) ?: HassConfig.DEFAULT_ENTITY,
            skipEntityId = prefs.getString("skip_entity_id", null) ?: HassConfig.DEFAULT_SKIP_ENTITY,
            skippedEntityId = prefs.getString("skipped_entity_id", null) ?: HassConfig.DEFAULT_SKIPPED_ENTITY,
        ),
    )
    override val config = _config.asStateFlow()

    private val _status = MutableStateFlow(
        prefs.getString("status", null)?.let { runCatching { Json.decodeFromString<Map<String, HassStatus>>(it) }.getOrNull() }.orEmpty(),
    )
    override val status = _status.asStateFlow()

    override fun save(config: HassConfig) {
        val sameHome = config.address == _config.value.address
        prefs.edit {
            putString("address", config.address)
            putString("token", config.token)
            putString("entity_id", config.entityId)
            putString("skip_entity_id", config.skipEntityId)
            putString("skipped_entity_id", config.skippedEntityId)
            // Of 0.1.1, which had a button for skipping, and could keep a skipped time in the sensor.
            remove("skip_button")
            remove("skip_at_once")
        }
        _config.value = config
        // What the old Home Assistant knew says nothing about another one.
        if (!sameHome) setStatus(emptyMap())
    }

    override fun setStatus(status: Map<String, HassStatus>) {
        prefs.edit { putString("status", Json.encodeToString(status)) }
        _status.value = status
    }
}
