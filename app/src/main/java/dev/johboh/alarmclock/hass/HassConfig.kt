package dev.johboh.alarmclock.hass

import android.content.Context
import androidx.core.content.edit
import dev.johboh.alarmclock.alarm.Alarm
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
    /** A skipped alarm makes way for the next one at once. Off: only when its time has passed. */
    val skipAtOnce: Boolean = true,
    /** The button in Home Assistant that skips the next alarm, see [HassSkip]. Empty: there is none. */
    val skipButton: String = "",
) {
    val complete: Boolean get() = address.isNotBlank() && token.isNotBlank() && isEntity(entityId)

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
        const val DEFAULT_PORT = 8123
        private const val DOMAIN = "input_datetime."

        /** [typed] as an entity id: "Next alarm" and "next_alarm" are input_datetime.next_alarm too. */
        fun entity(typed: String): String {
            val id = plainId(typed)
            return if (id.isEmpty() || '.' in id) id else DOMAIN + id
        }

        fun isEntity(id: String): Boolean = Regex("""input_datetime\.[a-z0-9_]+""").matches(id)

        const val EXAMPLE_BUTTON = "input_button.skip_next_alarm"

        /** The same for a button. Empty stays empty. */
        fun button(typed: String): String {
            val id = plainId(typed)
            return if (id.isEmpty() || '.' in id) id else "input_button.$id"
        }

        fun isButton(id: String): Boolean = Regex("""(input_)?button\.[a-z0-9_]+""").matches(id)

        private fun plainId(typed: String) = typed.trim().lowercase().replace(Regex("[ -]+"), "_")
    }
}

/** What one helper in Home Assistant has, as far as the app knows. */
@Serializable
data class HassStatus(
    /** The time it has, in epoch seconds ([NO_ALARM] when there is none), or null if it never got one. */
    val sent: Long? = null,
    /** When it got it, in epoch milliseconds. */
    val sentAt: Long? = null,
    /** Why it doesn't have the newest time. */
    val error: String? = null,
)

/**
 * What is sent when no alarm is on: one second into 1970. An input_datetime can't be empty, and this is what
 * the hassalarm app sends too, so the same automations work with both.
 */
const val NO_ALARM = 1L

/** The helper that gets the time of this alarm, or null if none does. */
fun Alarm.publishedTo(config: HassConfig): String? = if (publish) entityId.ifBlank { config.entityId } else null

/** The time to publish for this alarm, in epoch milliseconds: by its time and days, whether it is snoozed or not. */
fun Alarm.publishedTime(config: HassConfig, now: Long): Long? = when {
    !enabled -> null
    !config.skipAtOnce && skippedAt != null && skippedAt + HassSync.HOLD_MS > now -> skippedAt
    else -> nextAt
}

/**
 * The time each helper should have, in epoch seconds: that of the first of its alarms. Those in [known] that
 * no alarm uses any more are to have none, or they would keep a time at which nothing rings.
 */
fun timesToPublish(alarms: List<Alarm>, config: HassConfig, now: Long, known: Set<String> = emptySet()): Map<String, Long> {
    val published = alarms.filter { it.publish }.groupBy { it.publishedTo(config)!! }
    return (published.keys + known).associateWith { entity ->
        published[entity].orEmpty().mapNotNull { it.publishedTime(config, now) }.minOrNull()?.div(1000) ?: NO_ALARM
    }
}

/** What to tell the user about one alarm and Home Assistant. */
enum class PublishState {
    /** Home Assistant has the time of this alarm. */
    SENT,

    /** It is to get it: soon, or once what is wrong is put right. */
    NOT_YET,

    /** Another alarm with the same helper rings first. */
    LATER,

    /** The alarm is off, or only snoozed. */
    OFF,
}

/** Null when the alarm is not for Home Assistant. */
fun publishState(
    alarm: Alarm,
    alarms: List<Alarm>,
    config: HassConfig,
    status: Map<String, HassStatus>,
    now: Long,
): PublishState? {
    val entity = alarm.publishedTo(config) ?: return null
    val time = alarm.publishedTime(config, now)?.div(1000) ?: return PublishState.OFF
    return when {
        time != timesToPublish(alarms, config, now)[entity] -> PublishState.LATER
        time == status[entity]?.sent -> PublishState.SENT
        else -> PublishState.NOT_YET
    }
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
            skipAtOnce = prefs.getBoolean("skip_at_once", true),
            skipButton = prefs.getString("skip_button", null).orEmpty(),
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
            putBoolean("skip_at_once", config.skipAtOnce)
            putString("skip_button", config.skipButton)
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
