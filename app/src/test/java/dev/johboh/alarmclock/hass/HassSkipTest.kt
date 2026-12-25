package dev.johboh.alarmclock.hass

import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.alarm.Alarms
import dev.johboh.alarmclock.alarm.Days
import dev.johboh.alarmclock.alarm.FakeScheduler
import dev.johboh.alarmclock.alarm.FakeStore
import dev.johboh.alarmclock.alarm.NoEvents
import dev.johboh.alarmclock.other.OtherAlarm
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import mockwebserver3.junit4.MockWebServerRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

private const val SKIP = "input_datetime.skip_alarm_at"

class HassSkipTest {
    @get:Rule val serverRule = MockWebServerRule()
    private val server get() = serverRule.server

    private val zone = ZoneId.of("Europe/Stockholm")
    private var now = at("2026-12-26T06:20:00") // a Saturday
    private val log = mutableListOf<String>()
    private var others = emptyList<OtherAlarm>()

    // The alarms as they are in the app, with only the database and Android made up.
    private val rows = FakeStore()
    private val scheduler = FakeScheduler()
    private val alarms = Alarms(rows, scheduler, NoEvents(), now = { now })

    private val store = FakeHassStore()

    /** Kept when the app is started again. */
    private var handled: Long? = null
    private var skip = start()

    /** What Home Assistant answers. */
    private var answer = MockResponse(code = 404, body = """{"message": "Entity not found."}""")

    private fun start() = HassSkip(
        alarms::all,
        store,
        HassClient(),
        { handled },
        { handled = it },
        { alarm, at -> alarms.skip(alarm.id, at) },
        { alarms.cancelSnooze(it.id) },
        { level, message, _ -> log += "$level $message" },
        { now },
        { others },
    )

    private fun at(text: String): ZonedDateTime = LocalDateTime.parse(text).atZone(zone)
    private fun ms(text: String) = at(text).toInstant().toEpochMilli()

    @Before fun prepare() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = answer
        }
        store.save(HassConfig(server.url("/").toString(), "secret"))
    }

    private fun add(hour: Int, minute: Int, days: Int = Days.EVERY_DAY, publish: Boolean = true) =
        runBlocking { alarms.save(Alarm(hour = hour, minute = minute, days = days, publish = publish)).id }

    /** Home Assistant has [time] on its clock, which is that of the phone. */
    private fun has(time: String) {
        val timestamp = at(time.replace(' ', 'T')).toEpochSecond()
        answer = state(time, """"has_date": true, "has_time": true, "timestamp": $timestamp.0""")
    }

    private fun state(state: String, attributes: String = "") =
        MockResponse(code = 200, body = """{"entity_id": "$SKIP", "state": "$state", "attributes": {$attributes}}""")

    /** Some time later, unless it is to be [atOnce]. */
    private fun check(test: Boolean = false, atOnce: Boolean = false): HassResult = runBlocking {
        if (!atOnce) now = now.plusSeconds(10)
        skip.check(test)
    }

    private fun next(id: Long) = scheduler.times[id]

    @Test fun `skips the alarm that rings at that time, and only then`() {
        val id = add(7, 0)
        val other = add(6, 40)
        has("2026-12-26 07:00:00")
        assertEquals(HassResult.Ok, check())
        assertEquals("/api/states/$SKIP", server.takeRequest().url.encodedPath)
        assertEquals(ms("2026-12-27T07:00:00"), next(id))
        assertEquals("the next alarm is another one", ms("2026-12-26T06:40:00"), next(other))
        assertEquals("INFO $SKIP: has Sat 26 Dec 07:00:00. Skips 07:00, Sat 26 Dec 07:00", log.last())
    }

    @Test fun `the same time again does not skip tomorrow`() {
        val id = add(7, 0)
        has("2026-12-26 07:00:00")
        repeat(3) { check() }
        assertEquals(ms("2026-12-27T07:00:00"), next(id))
        // Nor when it has passed, or a day later.
        now = at("2026-12-26T07:05:00")
        check()
        now = at("2026-12-27T06:58:00")
        check()
        assertEquals(ms("2026-12-27T07:00:00"), next(id))
    }

    @Test fun `an alarm of another app can't be skipped, and the log says why`() {
        others = listOf(OtherAlarm("clock", ms("2026-12-26T06:30:00")))
        has("2026-12-26 06:30:00")
        check()
        assertEquals("WARN $SKIP: has Sat 26 Dec 06:30:00, but that is an alarm of another app, which only that app can skip. Nothing is skipped", log.last())
        val id = add(7, 0)
        assertEquals(ms("2026-12-26T07:00:00"), next(id))
    }

    @Test fun `the time of the next day is another request`() {
        val id = add(7, 0)
        has("2026-12-26 07:00:00")
        check()
        // Even while today's is still to come.
        has("2026-12-27 07:00:00")
        check()
        assertEquals(ms("2026-12-28T07:00:00"), next(id))
    }

    @Test fun `a time further ahead does not take the one before it`() {
        val id = add(7, 0)
        has("2026-12-27 07:00:00")
        check()
        assertEquals(ms("2026-12-26T07:00:00"), next(id))
        runBlocking {
            now = at("2026-12-26T07:00:00")
            alarms.fire(id)
        }
        assertEquals(ms("2026-12-28T07:00:00"), next(id))
    }

    @Test fun `an alarm that is skipped already stays as it is`() {
        val id = add(7, 0)
        runBlocking { alarms.skip(id, ms("2026-12-26T07:00:00")) }
        val before = rows.rows.value
        has("2026-12-26 07:00:00")
        check()
        assertEquals(before, rows.rows.value)
        // It is dealt with: undoing the skip holds.
        assertEquals(ms("2026-12-26T07:00:00") / 1000, handled)
        runBlocking { alarms.unskip(id, ms("2026-12-26T07:00:00")) }
        check()
        assertEquals(ms("2026-12-26T07:00:00"), next(id))
    }

    @Test fun `a skip that the user has undone is not done again`() {
        val id = add(7, 0)
        has("2026-12-26 07:00:00")
        check()
        runBlocking { alarms.unskip(id, ms("2026-12-26T07:00:00")) }
        check()
        assertEquals(ms("2026-12-26T07:00:00"), next(id))
        // The app was started again, and lost contact in between.
        answer = MockResponse(code = 502)
        check()
        has("2026-12-26 07:00:00")
        skip = start()
        check()
        now = at("2026-12-26T06:59:30")
        check()
        assertEquals(ms("2026-12-26T07:00:00"), next(id))
    }

    @Test fun `an alarm for once is turned off, and stays on when the user turns it on again`() {
        val id = add(7, 0, Days.ONCE)
        has("2026-12-26 07:00:00")
        check()
        assertNull(next(id))
        assertFalse(rows.rows.value[id]!!.enabled)
        runBlocking { alarms.setEnabled(id, true) }
        check()
        assertEquals(ms("2026-12-26T07:00:00"), next(id))
    }

    @Test fun `a time in the past, or at which nothing rings, skips nothing`() {
        val id = add(7, 0)
        val weekdays = add(8, 0, Days.WEEKDAYS)
        val off = add(9, 0)
        runBlocking { alarms.setEnabled(off, false) }
        val before = rows.rows.value
        for (time in listOf("2026-12-25 07:00:00", "2026-12-26 06:00:00", "2026-12-26 07:01:00", "2026-12-26 08:00:00", "2026-12-26 09:00:00")) {
            has(time)
            assertEquals(HassResult.Ok, check())
            assertEquals(time, before, rows.rows.value)
        }
        assertNull(handled)

        // Moved after Home Assistant asked, or deleted.
        has("2026-12-26 07:00:00")
        runBlocking { alarms.save(alarms.get(id)!!.copy(minute = 30)) }
        check()
        assertEquals(ms("2026-12-26T07:30:00"), next(id))
        runBlocking { alarms.delete(id) }
        check()
        assertEquals(ms("2026-12-28T08:00:00"), next(weekdays))
        assertTrue(log.last(), log.last().startsWith("WARN $SKIP: has ") && "Nothing is skipped" in log.last())
    }

    @Test fun `seconds don't matter`() {
        val id = add(7, 0)
        has("2026-12-26 07:00:15")
        check()
        assertEquals(ms("2026-12-27T07:00:00"), next(id))
        // The same minute again, and still only once.
        has("2026-12-26 07:00:59")
        check()
        assertEquals(ms("2026-12-27T07:00:00"), next(id))
    }

    @Test fun `without a real time nothing is skipped`() {
        val id = add(1, 0)
        val before = rows.rows.value
        val both = """"has_date": true, "has_time": true"""
        val answers = listOf(
            state("unknown", both),
            state("unavailable"),
            state(""),
            state("1970-01-01 01:00:01", "$both, \"timestamp\": 1.0"),
            state("1970-01-01 00:00:00", "$both, \"timestamp\": -3600.0"),
            state("1970-01-01 00:00:00", both),
            state("something", both),
        )
        for (one in answers) {
            answer = one
            assertEquals(HassResult.Ok, check())
        }
        assertEquals(before, rows.rows.value)
        assertEquals(ms("2026-12-27T01:00:00"), next(id))
        assertNull(handled)
    }

    @Test fun `it is the moment that counts if Home Assistant is in another time zone`() {
        val id = add(7, 0)
        // 07:00 in Stockholm on a clock in London.
        answer = state("2026-12-26 06:00:00", """"has_date": true, "has_time": true, "timestamp": ${ms("2026-12-26T07:00:00") / 1000}.0""")
        check()
        assertEquals(ms("2026-12-27T07:00:00"), next(id))
    }

    @Test fun `only alarms that are for Home Assistant are skipped, but all of that minute`() {
        val own = add(7, 0, publish = false)
        val first = add(7, 0)
        val second = add(7, 0, Days.WEEKEND)
        has("2026-12-26 07:00:00")
        check()
        assertEquals(ms("2026-12-26T07:00:00"), next(own))
        assertEquals(ms("2026-12-27T07:00:00"), next(first))
        assertEquals(ms("2026-12-27T07:00:00"), next(second))
    }

    @Test fun `without the sensor all goes on`() {
        val id = add(7, 0)
        assertEquals(HassResult.Missing, check())
        assertEquals(HassResult.Missing, check(test = true))
        repeat(3) { check() }
        assertEquals("told once", 1, log.size)
        assertEquals(ms("2026-12-26T07:00:00"), next(id))

        // Not wanted at all.
        val asked = server.requestCount
        store.save(store.config.value.copy(skipEntityId = ""))
        assertEquals(HassResult.Ok, check(test = true))
        assertEquals(asked, server.requestCount)
    }

    @Test fun `the sensor of the next alarm can't be the one for skipping`() {
        val id = add(7, 0)
        has("2026-12-26 07:00:00")
        store.save(store.config.value.copy(skipEntityId = HassConfig.DEFAULT_ENTITY))
        assertFalse((check(test = true) as HassResult.Failed).retry)
        store.save(store.config.value.copy(skipEntityId = "input_datetime.own"))
        runBlocking { alarms.save(alarms.get(id)!!.copy(entityId = "input_datetime.own")) }
        assertTrue(check() is HassResult.Failed)
        assertEquals(0, server.requestCount)
        assertEquals(ms("2026-12-26T07:00:00"), next(id))
    }

    @Test fun `it has to have a date and a time`() {
        add(7, 0)
        answer = state("07:00:00", """"has_date": false, "has_time": true, "timestamp": 25200""")
        assertEquals(HassResult.Failed("$SKIP has to be a helper with both date and time", retry = false), check(test = true))
    }

    @Test fun `it only looks when there is an alarm that can be skipped`() {
        val id = add(7, 0, publish = false)
        check()
        assertEquals(0, server.requestCount)
        runBlocking { alarms.save(alarms.get(id)!!.copy(publish = true)) }
        check()
        assertEquals(1, server.requestCount)
    }

    @Test fun `it does not look twice at the same moment, but just before an alarm it does after a failure`() {
        add(7, 0)
        has("1970-01-01 01:00:00")
        check()
        check(atOnce = true)
        assertEquals(1, server.requestCount)
        answer = MockResponse(code = 502)
        assertTrue(check() is HassResult.Failed)
        assertTrue(check(atOnce = true) is HassResult.Failed)
        assertEquals(2, server.requestCount)
        now = at("2026-12-26T06:58:00")
        check()
        check(atOnce = true)
        assertEquals(4, server.requestCount)
        assertTrue(log.last(), log.last().startsWith("WARN $SKIP: could not be read. ") && log.last().endsWith(". 07:00 rings"))
    }

    @Test fun `without an answer the alarm rings`() {
        val id = add(7, 0)
        server.close()
        assertTrue((check() as HassResult.Failed).retry)
        assertEquals(ms("2026-12-26T07:00:00"), next(id))
    }
}
