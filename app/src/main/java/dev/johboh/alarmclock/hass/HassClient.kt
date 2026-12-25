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
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit

sealed interface HassResult {
    data object Ok : HassResult

    /** [message] is for the user. [retry] is false when it takes the user to put it right. */
    data class Failed(
        val message: String,
        val retry: Boolean,
        /** False when Home Assistant has the right time all the same, as far as the app knows. */
        val pending: Boolean = true,
    ) : HassResult
}

/** When a button was pressed last, in epoch milliseconds. Null if it never was, or if [result] is a failure. */
data class Press(val at: Long?, val result: HassResult)

/** The time that a helper has, in epoch seconds. Null if [result] is a failure. */
data class Reading(val time: Long?, val result: HassResult)

/**
 * Sets a date and time helper in Home Assistant, in the same way as the hassalarm app: with the service
 * input_datetime.set_datetime.
 */
class HassClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(20, TimeUnit.SECONDS)
        // A redirected POST turns into a GET without the data, and the token should go nowhere else.
        .followRedirects(false)
        .build(),
) {
    /** Sets [entity] to [time], in epoch seconds, and checks that Home Assistant has it. */
    suspend fun send(config: HassConfig, entity: String, time: Long): HassResult = contact(config) { base ->
        val body = buildJsonObject {
            put("entity_id", entity)
            put("timestamp", time)
        }
        val set = Request.Builder()
            .url(base.at("api", "services", "input_datetime", "set_datetime"))
            .post(body.toString().toRequestBody("application/json".toMediaType()))
        val result = call(config, set) { HassResult.Ok }
        // Home Assistant says OK even if there is no such helper.
        if (result == HassResult.Ok) verify(config, base, entity, time) else result
    }

    /** The time that [entity] has, whoever set it. */
    suspend fun read(config: HassConfig, entity: String): Reading {
        var time: Long? = null
        val result = contact(config) { base ->
            helper(config, base, entity) {
                time = it
                HassResult.Ok
            }
        }
        return Reading(time.takeIf { result == HassResult.Ok }, result)
    }

    /** When the button [entity] was pressed last. */
    suspend fun pressed(config: HassConfig, entity: String): Press {
        var at: Long? = null
        val result = contact(config) { base ->
            call(config, Request.Builder().url(base.at("api", "states", entity)), missing = "Home Assistant has no $entity") {
                val state = Json.parseToJsonElement(it.body.string()).jsonObject["state"]?.jsonPrimitive?.content
                // "unknown" until it is pressed for the first time.
                at = state?.let { runCatching { OffsetDateTime.parse(state).toInstant().toEpochMilli() }.getOrNull() }
                HassResult.Ok
            }
        }
        return Press(at, result)
    }

    private suspend fun contact(config: HassConfig, block: (HttpUrl) -> HassResult): HassResult = withContext(Dispatchers.IO) {
        val base = config.url ?: return@withContext HassResult.Failed("\"${config.address}\" is not an address", retry = false)
        try {
            block(base)
        } catch (e: IOException) {
            HassResult.Failed("No contact with Home Assistant at $base: ${reason(e)}", retry = true)
        } catch (e: IllegalArgumentException) {
            // A token with characters that a header can't have.
            HassResult.Failed("The token has characters that can't be in one. Copy it again", retry = false)
        }
    }

    private fun reason(e: IOException): String = when (e) {
        is SocketTimeoutException -> "it doesn't answer"
        is UnknownHostException -> "there is no such address on this network"
        is ConnectException -> "nothing answers there"
        else -> e.describe()
    }

    private fun verify(config: HassConfig, base: HttpUrl, entity: String, time: Long): HassResult = helper(config, base, entity) {
        if (it == time) HassResult.Ok else HassResult.Failed("Home Assistant did not take the new time for $entity", retry = true)
    }

    /** Gives [onTime] the time that [entity] has, in epoch seconds. */
    private fun helper(config: HassConfig, base: HttpUrl, entity: String, onTime: (Long?) -> HassResult): HassResult {
        val state = Request.Builder().url(base.at("api", "states", entity))
        return call(config, state, missing = "Home Assistant has no $entity") {
            val attributes = Json.parseToJsonElement(it.body.string()).jsonObject["attributes"]?.jsonObject ?: JsonObject(emptyMap())
            fun isOn(name: String) = attributes[name]?.jsonPrimitive?.booleanOrNull == true
            if (!isOn("has_date") || !isOn("has_time")) {
                HassResult.Failed("$entity has to be a helper with both date and time", retry = false)
            } else {
                onTime(attributes["timestamp"]?.jsonPrimitive?.content?.toDoubleOrNull()?.toLong())
            }
        }
    }

    private fun call(config: HassConfig, request: Request.Builder, missing: String? = null, onSuccess: (Response) -> HassResult): HassResult {
        val built = request.header("Authorization", "Bearer ${config.token.trim()}").build()
        return client.newCall(built).execute().use { response ->
            val code = response.code
            when {
                response.isSuccessful -> try {
                    onSuccess(response)
                } catch (e: SerializationException) {
                    HassResult.Failed("The answer from ${built.url.host} is not from Home Assistant", retry = false)
                } catch (e: IllegalArgumentException) { // JSON, but of another shape
                    HassResult.Failed("The answer from ${built.url.host} is not from Home Assistant", retry = false)
                }
                response.isRedirect -> {
                    val to = response.header("Location")?.let { built.url.resolve(it) }
                    val address = to?.let { "${it.scheme}://${it.host}" + if (it.port == HttpUrl.defaultPort(it.scheme)) "" else ":${it.port}" }
                    HassResult.Failed("Home Assistant has moved" + (address?.let { " to $it: use that address" } ?: ""), retry = false)
                }
                code == 401 || code == 403 -> HassResult.Failed("Home Assistant does not accept the token", retry = false)
                code == 404 -> HassResult.Failed(missing ?: "There is no Home Assistant at ${built.url.host}:${built.url.port}", retry = false)
                code == 408 || code == 429 || code >= 500 -> HassResult.Failed("Home Assistant is not ready (HTTP $code)", retry = true)
                else -> HassResult.Failed("Home Assistant refused the time (HTTP $code)", retry = false)
            }
        }
    }

    private fun HttpUrl.at(vararg segments: String): HttpUrl =
        newBuilder().apply { segments.forEach { addPathSegment(it) } }.build()
}
