package dev.johboh.alarmclock.hass

import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.alarm.Alarms
import dev.johboh.alarmclock.alarm.Days
import dev.johboh.alarmclock.alarm.FakeScheduler
import dev.johboh.alarmclock.alarm.FakeStore
import dev.johboh.alarmclock.alarm.NoEvents
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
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

private const val NEXT = "input_datetime.next_alarm"
private const val SKIP = "input_datetime.skip_alarm_at"
private const val SKIPPED = "input_datetime.skipped_alarm"

/** Skipping from the app and from Home Assistant, with the three helpers and everything that uses them. */
class HassSkippedTest {
    @get:Rule val serverRule = MockWebServerRule()
    private val server get() = serverRule.server

    private val zone = ZoneId.of("Europe/Stockholm")
    private var now = LocalDateTime.parse("2026-12-25T22:00").atZone(zone) // a Friday
    private val home = FakeHome(NEXT, SKIP, SKIPPED)
    private val store = FakeHassStore()
    private val log = mutableListOf<String>()

    /** Kept when the app is started again. */
    private var report: SkipReport? = null
    private var handled: Long? = null

    private val alarms: Alarms = Alarms(
        FakeStore(),
        FakeScheduler(),
        object : NoEvents() {
            override fun skipped(alarm: Alarm, at: Long) = skipped.skipped(alarm, at)
            override fun unskipped(alarm: Alarm, at: Long) = skipped.unskipped(alarm, at)
        },
        now = { now },
    )
    private val client = HassClient()
    private val sync = HassSync(alarms::all, store, client, now = { now.toInstant().toEpochMilli() })
    private val skip = HassSkip(
        alarms::all,
        store,
        client,
        { handled },
        { handled = it },
        { alarm, at -> alarms.skip(alarm.id, at) },
        { alarms.cancelSnooze(it.id) },
        now = { now },
    )
    private var skipped = start()

    private fun start() = HassSkipped(
        alarms::all,
        { store.config.value },
        client,
        { report },
        { report = it },
        { level, message, _ -> log += "$level $message" },
    )

    private fun seconds(text: String) = LocalDateTime.parse(text).atZone(zone).toEpochSecond()
    private val saturday = seconds("2026-12-26T07:00")
    private val sunday = seconds("2026-12-27T07:00")
    private val monday = seconds("2026-12-28T07:00")

    @Before fun prepare() {
        server.dispatcher = home
        store.save(HassConfig(server.url("/").toString(), "secret"))
    }

    /** What the app does in the background after every change, and before every alarm. */
    private fun contact(): HassResult = runBlocking {
        now = now.plusSeconds(10)
        skip.check()
        sync.sync()
        skipped.send()
    }

    /** Something that the user does in the app. */
    private fun user(action: suspend Alarms.() -> Unit): HassResult {
        runBlocking { alarms.action() }
        return contact()
    }

    private fun add(days: Int = Days.EVERY_DAY, hour: Int = 7, publish: Boolean = true): Long {
        val id = runBlocking { alarms.save(Alarm(hour = hour, minute = 0, days = days, publish = publish)).id }
        contact()
        return id
    }

    @Test fun `a skip in the app is told at once, and the next alarm is the one after it`() {
        val id = add()
        assertEquals(saturday, home.times[NEXT])
        assertEquals(emptyList<Long>(), home.sent(SKIPPED))
        assertEquals(HassResult.Ok, user { skip(id, saturday * 1000) })
        assertEquals(sunday, home.times[NEXT])
        assertEquals(listOf(saturday), home.sent(SKIPPED))
        assertTrue(log.last(), log.last().startsWith("INFO $SKIPPED: set to ") && log.last().endsWith(", which is skipped"))
        // Told once: an automation there can clear it.
        home.times[SKIPPED] = NO_ALARM
        repeat(3) { contact() }
        assertEquals(listOf(saturday), home.sent(SKIPPED))
        // Not only the next alarm can be skipped.
        user { skip(id, monday * 1000) }
        assertEquals(sunday, home.times[NEXT])
        assertEquals(listOf(saturday, monday), home.sent(SKIPPED))
    }

    @Test fun `without another alarm there is no next one`() {
        val id = add(Days.ONCE)
        user { skip(id, saturday * 1000) }
        assertEquals(NO_ALARM, home.times[NEXT])
        assertEquals(saturday, home.times[SKIPPED])
        // Turning it on again is the only way to undo that.
        user { setEnabled(id, true) }
        assertEquals(saturday, home.times[NEXT])
        assertEquals(NO_ALARM, home.times[SKIPPED])
    }

    @Test fun `a skip by Home Assistant is told in the same way, and only once`() {
        add()
        home.times[SKIP] = saturday + 15 // the seconds don't matter
        contact()
        assertEquals(sunday, home.times[NEXT])
        assertEquals("the time of the alarm itself", listOf(saturday), home.sent(SKIPPED))

        val before = home.bodies.size
        contact()
        for (time in listOf(saturday, saturday + 30, saturday - 86_400, sunday + 60, NO_ALARM)) {
            home.times[SKIP] = time
            contact()
        }
        assertEquals("nothing was skipped, so nothing is sent", before, home.bodies.size)
        assertEquals(sunday, home.times[NEXT])
    }

    @Test fun `an undone skip is taken back`() {
        val id = add()
        user { skip(id, saturday * 1000) }
        user { unskip(id, saturday * 1000) }
        assertEquals(saturday, home.times[NEXT])
        assertEquals(listOf(saturday, NO_ALARM), home.sent(SKIPPED))
        // And skipped again.
        user { skip(id, saturday * 1000) }
        assertEquals(sunday, home.times[NEXT])
        assertEquals(saturday, home.times[SKIPPED])
    }

    @Test fun `an undone skip by Home Assistant holds, though it still asks for it`() {
        val id = add()
        home.times[SKIP] = saturday
        contact()
        user { unskip(id, saturday * 1000) }
        repeat(2) { contact() }
        assertEquals(saturday, home.times[NEXT])
        assertEquals(listOf(saturday, NO_ALARM), home.sent(SKIPPED))
    }

    @Test fun `undoing an earlier skip leaves the last one`() {
        val id = add()
        user { skip(id, saturday * 1000) }
        user { skip(id, sunday * 1000) }
        assertEquals(monday, home.times[NEXT])
        user { unskip(id, saturday * 1000) }
        assertEquals(saturday, home.times[NEXT])
        assertEquals(listOf(saturday, sunday), home.sent(SKIPPED))
    }

    @Test fun `turning off, moving and deleting are no skips`() {
        val id = add()
        user { setEnabled(id, false) }
        assertEquals(NO_ALARM, home.times[NEXT])
        user { setEnabled(id, true) }
        assertEquals(saturday, home.times[NEXT])
        user { save(get(id)!!.copy(hour = 8)) }
        assertEquals(saturday + 3_600, home.times[NEXT])
        user { delete(id) }
        assertEquals(NO_ALARM, home.times[NEXT])
        assertEquals(emptyList<Long>(), home.sent(SKIPPED))
    }

    @Test fun `moving or turning off an alarm with a skip says nothing either`() {
        val id = add()
        user { skip(id, saturday * 1000) }
        user { save(get(id)!!.copy(hour = 8)) }
        assertEquals(saturday + 3_600, home.times[NEXT])
        user { setEnabled(id, false) }
        assertEquals(listOf(saturday), home.sent(SKIPPED))
    }

    @Test fun `without the sensor in the settings the rest works`() {
        store.save(store.config.value.copy(skippedEntityId = ""))
        val id = add()
        user { skip(id, saturday * 1000) }
        assertEquals(sunday, home.times[NEXT])
        home.times[SKIP] = sunday
        assertEquals(HassResult.Ok, contact())
        assertEquals(monday, home.times[NEXT])
        user { unskip(id, saturday * 1000) }
        assertEquals(saturday, home.times[NEXT])
        assertEquals(setOf(NEXT), home.bodies.map { it.substringAfter("entity_id\":\"").substringBefore('"') }.toSet())
        // An old skip isn't told later.
        user { skip(id, saturday * 1000) }
        store.save(store.config.value.copy(skippedEntityId = SKIPPED))
        contact()
        assertEquals(emptyList<Long>(), home.sent(SKIPPED))
    }

    @Test fun `without the sensor in Home Assistant the rest works`() {
        home.times -= SKIPPED
        val id = add()
        assertEquals(HassResult.Missing, user { skip(id, saturday * 1000) })
        assertEquals(sunday, home.times[NEXT])
        assertNull(store.status.value[NEXT]!!.error)
        assertEquals(HassResult.Ok, contact())
        assertEquals(listOf("INFO"), log.map { it.substringBefore(' ') })
        assertEquals(HassResult.Missing, runBlocking { skipped.send(test = true) })
        // From when it is there.
        home.times[SKIPPED] = null
        contact()
        assertNull(home.times[SKIPPED])
        user { skip(id, sunday * 1000) }
        assertEquals(sunday, home.times[SKIPPED])
    }

    @Test fun `a skip without contact is told later, also after the app was started again`() {
        val id = add()
        home.answer = MockResponse(code = 502)
        assertTrue((user { skip(id, saturday * 1000) } as HassResult.Failed).retry)
        contact()
        assertEquals("one line for the same failure", 1, log.size)
        skipped = start()
        home.answer = null
        contact()
        assertEquals(sunday, home.times[NEXT])
        assertEquals(listOf(saturday), home.sent(SKIPPED))
        contact()
        assertEquals(1, home.sent(SKIPPED).size)
    }

    @Test fun `only of alarms that are for Home Assistant`() {
        add(hour = 9)
        val own = add(publish = false)
        user { skip(own, saturday * 1000) }
        assertEquals(saturday + 2 * 3_600, home.times[NEXT])
        assertEquals(emptyList<Long>(), home.sent(SKIPPED))
    }

    @Test fun `it does not take a sensor that has another use`() {
        val id = add()
        user { skip(id, saturday * 1000) }
        for (entity in listOf(NEXT, SKIP, "input_datetime.own")) {
            store.save(store.config.value.copy(skippedEntityId = entity))
            home.times["input_datetime.own"] = null
            report = SkipReport(sunday)
            runBlocking { alarms.save(alarms.get(id)!!.copy(entityId = "input_datetime.own")) }
            val before = home.bodies.size
            assertFalse((runBlocking { skipped.send() } as HassResult.Failed).retry)
            assertEquals(before, home.bodies.size)
        }
    }

    @Test fun `a test only looks if the sensor is there, and right`() {
        add()
        assertEquals(HassResult.Ok, runBlocking { skipped.send(test = true) })
        assertEquals(emptyList<Long>(), home.sent(SKIPPED))
        home.hasTime = false
        assertFalse((runBlocking { skipped.send(test = true) } as HassResult.Failed).retry)
    }
}
