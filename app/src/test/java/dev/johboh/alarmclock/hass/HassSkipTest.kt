package dev.johboh.alarmclock.hass

import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.alarm.Days
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.junit4.MockWebServerRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.time.Instant

class HassSkipTest {
    @get:Rule val serverRule = MockWebServerRule()
    private val server get() = serverRule.server

    private val hour = 60 * 60 * 1000L
    private var now = ms("2026-12-25T06:58:00Z")
    private val seven = ms("2026-12-25T07:00:00Z")
    private var alarms = listOf(alarm(seven))
    private var doneUntil = 0L
    private val skipped = mutableListOf<Alarm>()
    private val log = mutableListOf<String>()
    private val store = object : HassStore {
        override val config = MutableStateFlow(HassConfig())
        override val status = MutableStateFlow(emptyMap<String, HassStatus>())
        override fun save(config: HassConfig) {
            this.config.value = config
        }
        override fun setStatus(status: Map<String, HassStatus>) = Unit
    }
    private val skip = HassSkip({ alarms }, store, HassClient(), { doneUntil }, { doneUntil = it }, { skipped += it }, { level, message, _ -> log += "$level $message" }, { now })

    private fun ms(text: String) = Instant.parse(text).toEpochMilli()
    private fun alarm(at: Long?, publish: Boolean = true) =
        Alarm(hour = 7, minute = 0, days = Days.EVERY_DAY, enabled = true, publish = publish, nextAt = at)

    @Before fun start() = store.save(HassConfig(server.url("/").toString(), "secret", skipButton = "input_button.skip"))

    private fun check(state: String, test: Boolean = false): HassResult {
        now += 10_000
        server.enqueue(MockResponse(code = 200, body = """{"entity_id": "input_button.skip", "state": "$state", "attributes": {}}"""))
        return runBlocking { skip.check(test) }
    }

    @Test fun `pressed before the alarm it is skipped, once`() {
        assertEquals(HassResult.Ok, check("2026-12-25T06:40:00.123456+00:00"))
        assertEquals("/api/states/input_button.skip", server.takeRequest().url.encodedPath)
        assertEquals(alarms, skipped)

        // The same press is there for ever. The next alarm rings, even if it is soon.
        alarms = listOf(alarm(seven + hour))
        check("2026-12-25T06:40:00.123456+00:00")
        assertEquals(1, skipped.size)
        check("2026-12-25T07:10:00+00:00")
        assertEquals(2, skipped.size)
    }

    @Test fun `the time of the press can be in another time zone`() {
        check("2026-12-25T07:40:00+01:00")
        assertEquals(1, skipped.size)
    }

    @Test fun `never pressed, or gone`() {
        assertEquals(HassResult.Ok, check("unknown"))
        check("unavailable")
        assertTrue(skipped.isEmpty())
        assertEquals("INFO input_button.skip: never pressed. 07:00 rings", log.last())
    }

    @Test fun `it does not ask twice at the same moment, but after a failure it does`() {
        check("unknown")
        runBlocking { skip.check() }
        assertEquals(1, server.requestCount)
        now += 60_000
        repeat(2) {
            server.enqueue(MockResponse(code = 502))
            runBlocking { skip.check() }
        }
        assertEquals(3, server.requestCount)
        // Hours before the alarm that is of no use.
        alarms = listOf(alarm(seven + 5 * hour))
        assertTrue(runBlocking { skip.check() } is HassResult.Failed)
        assertEquals(3, server.requestCount)
        assertTrue(log.last(), log.last().startsWith("WARN input_button.skip: could not be asked. "))
    }

    @Test fun `long before the alarm the same answer is logged once`() {
        alarms = listOf(alarm(seven + 5 * hour))
        repeat(3) { check("2026-12-24T07:05:00+00:00") }
        assertEquals(3, server.requestCount)
        assertEquals(1, log.size)
    }

    @Test fun `pressed just after the alarm of yesterday it does not skip that of today`() {
        check("2026-12-24T07:05:00+00:00")
        assertTrue(skipped.isEmpty())
    }

    @Test fun `a press from before the alarm was changed, or before another one rang, is of no use`() {
        doneUntil = ms("2026-12-25T06:45:00Z")
        check("2026-12-25T06:40:00+00:00")
        assertTrue(skipped.isEmpty())
    }

    @Test fun `only an alarm that is for Home Assistant can be skipped`() {
        val other = alarm(seven, publish = false)
        val own = alarm(seven + hour)
        assertEquals(own, skippedBy(now, listOf(other, own), after = 0, now = now))
        assertNull(skippedBy(now, listOf(other), after = 0, now = now))
        assertNull(skippedBy(now, listOf(own.copy(enabled = false)), after = 0, now = now))
        assertNull("it rings already", skippedBy(now, listOf(alarm(now)), after = 0, now = now))
    }

    @Test fun `it is the end of a snooze if that is next`() {
        val snoozed = alarm(seven + 24 * hour).copy(snoozedUntil = seven)
        assertEquals(snoozed, skippedBy(now, listOf(alarm(seven + hour), snoozed), after = 0, now = now))
    }

    @Test fun `it only asks when there can be something to skip`() {
        alarms = listOf(alarm(seven + 13 * hour), alarm(seven, publish = false))
        runBlocking { skip.check() }
        store.save(store.config.value.copy(skipButton = ""))
        alarms = listOf(alarm(seven))
        runBlocking { skip.check(test = true) }
        assertEquals(0, server.requestCount)
    }

    @Test fun `without an answer the alarm rings`() {
        server.enqueue(MockResponse(code = 502))
        assertTrue((runBlocking { skip.check() } as HassResult.Failed).retry)
        server.enqueue(MockResponse(code = 404, body = """{"message": "Entity not found."}"""))
        assertEquals(HassResult.Failed("Home Assistant has no input_button.skip", retry = false), runBlocking { skip.check(test = true) })
        server.close()
        assertTrue(runBlocking { skip.check() } is HassResult.Failed)
        assertTrue(skipped.isEmpty())
    }
}
