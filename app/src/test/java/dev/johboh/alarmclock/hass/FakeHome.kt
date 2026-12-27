package dev.johboh.alarmclock.hass

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest

/** A Home Assistant with date and time helpers, for the token "secret". It can be told to answer something else. */
class FakeHome(vararg entities: String) : Dispatcher() {
    /** What each helper has, in epoch seconds. */
    val times = mutableMapOf<String, Long?>(*entities.map { it to null }.toTypedArray())
    var hasTime = true

    /** The helpers that only have a date, even if [hasTime]. */
    val dates = mutableSetOf<String>()
    var answer: MockResponse? = null

    /** What it was sent, also for helpers that aren't there. */
    val bodies = mutableListOf<String>()

    /** The times that [entity] was set to. */
    fun sent(entity: String): List<Long> = bodies.map { Json.parseToJsonElement(it).jsonObject }
        .filter { it["entity_id"]!!.jsonPrimitive.content == entity }.map { it["timestamp"]!!.jsonPrimitive.content.toLong() }

    override fun dispatch(request: RecordedRequest): MockResponse {
        answer?.let { return it }
        if (request.headers["Authorization"] != "Bearer secret") return MockResponse(code = 401, body = "401: Unauthorized")
        val path = request.url.encodedPath
        val entity = path.removePrefix("/api/states/")
        return when {
            path == "/api/services/input_datetime/set_datetime" -> {
                val body = request.body!!.utf8()
                bodies += body
                val data = Json.parseToJsonElement(body).jsonObject
                val id = data["entity_id"]!!.jsonPrimitive.content
                if (id in times) times[id] = data["timestamp"]!!.jsonPrimitive.content.toLong()
                MockResponse(code = 200, body = "[]")
            }
            entity in times -> MockResponse(
                code = 200,
                body = """{"entity_id": "$entity", "state": "x", "attributes": {"has_date": true, "has_time": ${hasTime && entity !in dates}, "timestamp": ${times[entity]}.0}}""",
            )
            else -> MockResponse(code = 404, body = """{"message": "Entity not found."}""")
        }
    }
}

/** The settings and what is known of Home Assistant, in memory. */
class FakeHassStore : HassStore {
    override val config = MutableStateFlow(HassConfig())
    override val status = MutableStateFlow(emptyMap<String, HassStatus>())
    override fun save(config: HassConfig) {
        this.config.value = config
    }
    override fun setStatus(status: Map<String, HassStatus>) {
        this.status.value = status
    }
}
