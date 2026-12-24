package dev.johboh.alarmclock.hass

import dev.johboh.alarmclock.alarm.Alarm
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import mockwebserver3.junit4.MockWebServerRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

private const val ALL = "input_datetime.next_alarm"
private const val OWN = "input_datetime.own"

class HassSyncTest {
    @get:Rule val serverRule = MockWebServerRule()
    private val server get() = serverRule.server

    /** A Home Assistant with its helpers and their times, that can be told to answer something else. */
    private val home = mutableMapOf<String, Long?>(ALL to null, OWN to null)
    private var hasTime = true
    private var answer: MockResponse? = null
    private val bodies = mutableListOf<String>()

    private val store = object : HassStore {
        override val config = MutableStateFlow(HassConfig())
        override val status = MutableStateFlow(emptyMap<String, HassStatus>())
        override fun save(config: HassConfig) {
            this.config.value = config
        }
        override fun setStatus(status: Map<String, HassStatus>) {
            this.status.value = status
        }
    }
    private var alarms = listOf(alarm(1_800_000_000))
    private val sync = HassSync({ alarms }, store, HassClient(), now = { 42 }, hint = { "A hint" })

    private fun alarm(at: Long, entity: String = "") = Alarm(hour = 7, minute = 0, publish = true, entityId = entity, nextAt = at * 1000)

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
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
                        if (id in home) home[id] = data["timestamp"]!!.jsonPrimitive.content.toLong()
                        MockResponse(code = 200, body = "[]")
                    }
                    entity in home -> MockResponse(
                        code = 200,
                        body = """{"entity_id": "$entity", "state": "x", "attributes": {"has_date": true, "has_time": $hasTime, "timestamp": ${home[entity]}.0}}""",
                    )
                    else -> MockResponse(code = 404, body = """{"message": "Entity not found."}""")
                }
            }
        }
        store.save(HassConfig(server.url("/").toString(), " secret ", ALL))
    }

    private fun run(test: Boolean = false) = runBlocking { sync.sync(test) }

    private fun failed() = run() as HassResult.Failed

    @Test fun `sends the time like hassalarm does, and checks that it arrived`() {
        assertEquals(HassResult.Ok, run())
        assertEquals(listOf("""{"entity_id":"$ALL","timestamp":1800000000}"""), bodies)
        assertEquals(mapOf(ALL to HassStatus(1_800_000_000, 42)), store.status.value)
        assertEquals(2, server.requestCount)
    }

    @Test fun `the same time is not sent twice, except as a test`() {
        run()
        run()
        assertEquals(1, bodies.size)
        run(test = true)
        assertEquals(2, bodies.size)
    }

    @Test fun `a test works without any alarm`() {
        alarms = emptyList()
        assertEquals(HassResult.Ok, run())
        assertTrue(bodies.isEmpty())
        assertEquals(HassResult.Ok, run(test = true))
        assertEquals(NO_ALARM, home[ALL])
    }

    @Test fun `an alarm with its own sensor goes there`() {
        alarms = listOf(alarm(1_800_000_000), alarm(1_700_000_000, OWN))
        run()
        assertEquals(mapOf<String, Long?>(ALL to 1_800_000_000, OWN to 1_700_000_000), home)

        // Only what changed is sent.
        alarms = listOf(alarm(1_800_000_000), alarm(1_750_000_000, OWN))
        run()
        assertEquals(3, bodies.size)
    }

    @Test fun `a sensor that is not used any more is cleared once and forgotten`() {
        alarms = listOf(alarm(1_800_000_000), alarm(1_700_000_000, OWN))
        run()
        alarms = listOf(alarm(1_800_000_000))
        run()
        run()
        assertEquals(NO_ALARM, home[OWN])
        assertEquals(3, bodies.size)
        assertEquals(setOf(ALL), store.status.value.keys)
    }

    @Test fun `a sensor that is gone on both sides is no error`() {
        alarms = listOf(alarm(1_800_000_000), alarm(1_700_000_000, OWN))
        run()
        alarms = listOf(alarm(1_800_000_000))
        home -= OWN
        run()
        assertEquals(setOf(ALL), store.status.value.keys)
        assertEquals(HassResult.Ok, run())
    }

    @Test fun `another sensor in the settings clears the old one`() {
        run()
        store.save(store.config.value.copy(entityId = OWN))
        run()
        assertEquals(mapOf<String, Long?>(ALL to NO_ALARM, OWN to 1_800_000_000), home)
    }

    @Test fun `one sensor that fails does not stop the others`() {
        home -= OWN
        alarms = listOf(alarm(1_700_000_000, OWN), alarm(1_800_000_000))
        assertEquals(HassResult.Failed("Home Assistant has no $OWN", retry = false), run())
        assertEquals(1_800_000_000L, home[ALL])
        assertEquals("Home Assistant has no $OWN", store.status.value[OWN]?.error)
        home[OWN] = null
        assertEquals(HassResult.Ok, run())
        assertEquals(1_700_000_000L, home[OWN])
    }

    @Test fun `without an alarm that is on, it is 1970`() {
        run()
        alarms = listOf(alarms.single().copy(enabled = false, nextAt = null))
        run()
        assertEquals(1L, home[ALL])
    }

    @Test fun `nothing is sent until it is set up`() {
        store.save(store.config.value.copy(token = ""))
        assertEquals(HassResult.Ok, run())
        assertEquals(0, server.requestCount)
    }

    @Test fun `mistakes in the settings are explained, and not tried again`() {
        hasTime = false
        assertTrue(failed().message.contains("both date and time"))
        store.save(store.config.value.copy(token = "wrong"))
        assertEquals(HassResult.Failed("Home Assistant does not accept the token", retry = false), run())
        store.save(store.config.value.copy(token = "sec\nret"))
        assertFalse(failed().retry)
    }

    @Test fun `a redirect is not followed, but explained`() {
        answer = MockResponse.Builder().code(301).setHeader("Location", "https://ha.example.com/api/").build()
        assertEquals(HassResult.Failed("Home Assistant has moved to https://ha.example.com: use that address", retry = false), run())
        assertEquals(1, server.requestCount)
    }

    @Test fun `something else at the address`() {
        answer = MockResponse(code = 200, body = "<html>Welcome</html>")
        assertTrue(failed().message.contains("is not from Home Assistant"))
        answer = MockResponse(code = 200, body = "[]")
        assertTrue(failed().message.contains("is not from Home Assistant"))
    }

    @Test fun `trouble that passes is tried again, and what was sent is remembered`() {
        run()
        alarms = listOf(alarm(1_900_000_000))
        answer = MockResponse(code = 502)
        assertTrue(failed().retry)
        assertEquals(HassStatus(1_800_000_000, 42, "Home Assistant is not ready (HTTP 502). A hint"), store.status.value[ALL])
        answer = null
        run()
        assertEquals(HassStatus(1_900_000_000, 42), store.status.value[ALL])
    }

    @Test fun `no contact is tried again`() {
        server.close()
        val result = failed()
        assertTrue(result.retry)
        assertTrue(result.message, result.message.startsWith("No contact with Home Assistant at http://"))
        assertTrue(result.message.endsWith(". A hint"))
    }
}
