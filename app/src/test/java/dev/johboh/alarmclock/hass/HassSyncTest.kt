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
    private var now = 0L
    private val log = mutableListOf<String>()
    private val sync = HassSync(
        { alarms },
        store,
        HassClient(),
        { level, message, _ -> log += "$level $message" },
        now = { now },
        connection = { "Wi-Fi" },
        hint = { "A hint" },
    )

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

    /** A minute after the last time, unless it is to be [atOnce]. */
    private fun run(test: Boolean = false, atOnce: Boolean = false) = runBlocking {
        if (!atOnce) now += 60_000
        sync.sync(test)
    }

    private fun failed() = run() as HassResult.Failed

    @Test fun `sends the time like hassalarm does, and checks that it arrived`() {
        assertEquals(HassResult.Ok, run())
        assertEquals(listOf("""{"entity_id":"$ALL","timestamp":1800000000}"""), bodies)
        assertEquals(mapOf(ALL to HassStatus(1_800_000_000, now)), store.status.value)
        assertEquals(2, server.requestCount)
    }

    @Test fun `the same time is not sent twice, except as a test`() {
        run()
        run()
        assertEquals(1, bodies.size)
        run(test = true)
        assertEquals(2, bodies.size)
    }

    @Test fun `it looks if Home Assistant still has the time, but not again at the same moment`() {
        run()
        assertEquals(2, server.requestCount)
        run(atOnce = true)
        assertEquals(2, server.requestCount)
        run()
        assertEquals(3, server.requestCount)
        run(atOnce = true)
        assertEquals("also after a second look", 3, server.requestCount)
        assertEquals(1, bodies.size)
        assertEquals(HassStatus(1_800_000_000, now), store.status.value[ALL])
        assertTrue(log.last(), log.last().startsWith("INFO $ALL: has ") && log.last().endsWith(", as it should (0 ms, Wi-Fi)"))
        // Another time is sent at once.
        alarms = listOf(alarm(1_900_000_000))
        run(atOnce = true)
        assertEquals(1_900_000_000L, home[ALL])
    }

    @Test fun `a failure at the same moment is not tried again, but still a failure`() {
        answer = MockResponse(code = 502)
        val first = run()
        assertEquals(first, run(atOnce = true))
        assertEquals(1, server.requestCount)
        assertEquals(1, log.size)
        run()
        assertEquals(2, server.requestCount)
        // With other settings it is another matter.
        store.save(store.config.value.copy(skipAtOnce = false))
        run(atOnce = true)
        assertEquals(3, server.requestCount)
    }

    @Test fun `a time that was changed in Home Assistant is put right`() {
        run()
        home[ALL] = 1_600_000_000
        assertEquals(HassResult.Ok, run())
        assertEquals(1_800_000_000L, home[ALL])
        assertEquals(listOf("INFO", "WARN", "INFO"), log.map { it.substringBefore(' ') })
        assertTrue(log[1], log[1].endsWith("which this app didn't set"))
    }

    @Test fun `without contact it says so, but there is no hurry if Home Assistant had the time`() {
        run()
        val seen = now
        answer = MockResponse(code = 502)
        val result = failed()
        assertTrue(result.retry)
        assertFalse(result.pending)
        assertEquals(HassStatus(1_800_000_000, seen, "Home Assistant is not ready (HTTP 502). A hint"), store.status.value[ALL])
        // With another time to send there is.
        alarms = listOf(alarm(1_900_000_000))
        assertTrue(failed().pending)
        assertEquals(listOf("WARN", "ERROR"), log.takeLast(2).map { it.substringBefore(' ') })
        answer = null
        run()
        assertEquals(null, store.status.value[ALL]?.error)
    }

    @Test fun `the token is never in the log`() {
        run()
        answer = MockResponse(code = 401)
        run(test = true)
        store.save(store.config.value.copy(token = "sec\nret"))
        run(test = true)
        assertEquals(3, log.size)
        assertTrue(log.none { "secret" in it || "sec\n" in it })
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
        val seen = now
        alarms = listOf(alarm(1_900_000_000))
        answer = MockResponse(code = 502)
        assertTrue(failed().retry)
        assertEquals(HassStatus(1_800_000_000, seen, "Home Assistant is not ready (HTTP 502). A hint"), store.status.value[ALL])
        answer = null
        run()
        assertEquals(HassStatus(1_900_000_000, now), store.status.value[ALL])
    }

    @Test fun `no contact is tried again`() {
        server.close()
        val result = failed()
        assertTrue(result.retry)
        assertTrue(result.message, result.message.startsWith("No contact with Home Assistant at http://"))
        assertTrue(result.message.endsWith(". A hint"))
    }
}
