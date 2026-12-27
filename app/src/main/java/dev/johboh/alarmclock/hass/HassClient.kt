package dev.johboh.alarmclock.hass

import dev.johboh.alarmclock.describe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit

sealed interface HassResult {
    data object Ok : HassResult

    /** Home Assistant has no such helper, and needn't have. */
    data object Missing : HassResult

    /** [message] is for the user. [retry] is false when it takes the user to put it right. */
    data class Failed(
        val message: String,
        val retry: Boolean,
        /** False when Home Assistant has the right time all the same, as far as the app knows. */
        val pending: Boolean = true,
        /** It is only about this one sensor: Home Assistant answers, but doesn't have it, or it is of another type. */
        val sensor: Boolean = false,
    ) : HassResult
}

/** The time that a helper has, in epoch seconds. Null if it has none, or if [result] isn't [HassResult.Ok]. */
data class Reading(val time: Long?, val result: HassResult)

/**
 * Sets a date and time helper in Home Assistant, with the service input_datetime.set_datetime.
 */
class HassClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(20, TimeUnit.SECONDS)
        // A redirected POST turns into a GET without the data, and the token should go nowhere else.
        .followRedirects(false)
        .build(),
) {
    /** Sets [entity] to [time], in epoch seconds, and checks that Home Assistant has it. */
    suspend fun send(config: HassConfig, entity: String, time: Long): HassResult = send(config, entity, time, noHelper(entity))

    /** The same, but that [entity] isn't there is no failure. */
    suspend fun sendOptional(config: HassConfig, entity: String, time: Long): HassResult = send(config, entity, time, HassResult.Missing)

    private suspend fun send(config: HassConfig, entity: String, time: Long, missing: HassResult): HassResult = contact(config) { base ->
        val body = buildJsonObject {
            put("entity_id", entity)
            put("timestamp", time)
        }
        val set = Request.Builder()
            .url(base.at("api", "services", "input_datetime", "set_datetime"))
            .post(body.toString().toRequestBody("application/json".toMediaType()))
        val result = call(config, set) { HassResult.Ok }
        // Home Assistant says OK even if there is no such helper.
        if (result == HassResult.Ok) verify(config, base, entity, time, missing) else result
    }

    /** The time that [entity] has, whoever set it. */
    suspend fun read(config: HassConfig, entity: String): Reading = read(config, entity, noHelper(entity))

    /** The same, but that [entity] isn't there is no failure. */
    suspend fun readOptional(config: HassConfig, entity: String): Reading = read(config, entity, HassResult.Missing)

    private suspend fun read(config: HassConfig, entity: String, missing: HassResult): Reading {
        var time: Long? = null
        val result = contact(config) { base ->
            helper(config, base, entity, missing) {
                time = it
                HassResult.Ok
            }
        }
        return Reading(time.takeIf { result == HassResult.Ok }, result)
    }

    private suspend fun contact(config: HassConfig, block: (HttpUrl) -> HassResult): HassResult = withContext(Dispatchers.IO) {
        val base = config.url ?: return@withContext HassResult.Failed("\"${config.address}\" is not a valid address", retry = false)
        try {
            block(base)
        } catch (e: IOException) {
            HassResult.Failed("Could not reach Home Assistant at $base: ${reason(e)}", retry = true)
        } catch (e: IllegalArgumentException) {
            // A token with characters that a header can't have.
            HassResult.Failed("The token contains characters that don't belong there. Try copying it again", retry = false)
        }
    }

    private fun reason(e: IOException): String = when (e) {
        is SocketTimeoutException -> "it doesn't answer"
        is UnknownHostException -> "there is no such address on this network"
        is ConnectException -> "nothing answers there"
        else -> e.describe()
    }

    private fun verify(config: HassConfig, base: HttpUrl, entity: String, time: Long, missing: HassResult): HassResult =
        helper(config, base, entity, missing) {
            if (it == time) HassResult.Ok else HassResult.Failed("Home Assistant did not accept the new time for $entity", retry = true)
        }

    private fun noHelper(entity: String) = HassResult.Failed("Home Assistant has no sensor called $entity", retry = false, sensor = true)

    /** Gives [onTime] the time that [entity] has, in epoch seconds, or null if it has none. */
    private fun helper(config: HassConfig, base: HttpUrl, entity: String, missing: HassResult, onTime: (Long?) -> HassResult): HassResult {
        val state = Request.Builder().url(base.at("api", "states", entity))
        return call(config, state, missing) {
            val answer = Json.parseToJsonElement(it.body.string()).jsonObject
            val text = answer["state"]?.jsonPrimitive?.content.orEmpty()
            if (text in NO_STATE) return@call onTime(null)
            val attributes = answer["attributes"]?.jsonObject ?: JsonObject(emptyMap())
            fun isOn(name: String) = attributes[name]?.jsonPrimitive?.booleanOrNull == true
            if (!isOn("has_date") || !isOn("has_time")) {
                HassResult.Failed("$entity has to be a helper with both date and time", retry = false, sensor = true)
            } else {
                // The moment itself, whatever the time zones of Home Assistant and the phone. The text is Home Assistant's local time.
                onTime(attributes["timestamp"]?.jsonPrimitive?.content?.toDoubleOrNull()?.toLong() ?: localTime(text))
            }
        }
    }

    private fun call(config: HassConfig, request: Request.Builder, missing: HassResult? = null, onSuccess: (Response) -> HassResult): HassResult {
        val built = request.header("Authorization", "Bearer ${config.token.trim()}").build()
        return client.newCall(built).execute().use { response ->
            val code = response.code
            when {
                response.isSuccessful -> try {
                    onSuccess(response)
                } catch (e: SerializationException) {
                    HassResult.Failed("${built.url.host} answered, but it doesn't seem to be Home Assistant", retry = false)
                } catch (e: IllegalArgumentException) { // JSON, but of another shape
                    HassResult.Failed("${built.url.host} answered, but it doesn't seem to be Home Assistant", retry = false)
                }
                response.isRedirect -> {
                    val to = response.header("Location")?.let { built.url.resolve(it) }
                    val address = to?.let { "${it.scheme}://${it.host}" + if (it.port == HttpUrl.defaultPort(it.scheme)) "" else ":${it.port}" }
                    HassResult.Failed("Home Assistant has moved" + (address?.let { " to $it. Use that address instead" } ?: ""), retry = false)
                }
                code == 401 || code == 403 -> HassResult.Failed("Home Assistant does not accept the access token", retry = false)
                code == 404 -> missing ?: HassResult.Failed("Could not find Home Assistant at ${built.url.host}:${built.url.port}", retry = false)
                code == 408 || code == 429 || code >= 500 -> HassResult.Failed("Home Assistant is not ready yet (HTTP $code)", retry = true)
                else -> HassResult.Failed("Home Assistant refused the time (HTTP $code)", retry = false)
            }
        }
    }

    /** "2026-12-26 07:00:00" on the phone's clock, in epoch seconds. */
    private fun localTime(text: String): Long? =
        runCatching { LocalDateTime.parse(text.replace(' ', 'T')).atZone(ZoneId.systemDefault()).toEpochSecond() }.getOrNull()

    private fun HttpUrl.at(vararg segments: String): HttpUrl =
        newBuilder().apply { segments.forEach { addPathSegment(it) } }.build()

    private companion object {
        /** What Home Assistant says when there is nothing to say. */
        val NO_STATE = setOf("", "unknown", "unavailable")
    }
}
