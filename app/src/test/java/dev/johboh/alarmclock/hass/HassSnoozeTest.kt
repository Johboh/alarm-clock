package dev.johboh.alarmclock.hass

import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.alarm.Alarms
import dev.johboh.alarmclock.alarm.Days
import dev.johboh.alarmclock.alarm.FakeScheduler
import dev.johboh.alarmclock.alarm.FakeStore
import dev.johboh.alarmclock.alarm.NoEvents
import kotlinx.coroutines.runBlocking
import mockwebserver3.junit4.MockWebServerRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

private const val NEXT = "input_datetime.next_alarm"
private const val SKIP = "input_datetime.skip_alarm_at"
private const val SKIPPED = "input_datetime.skipped_alarm"

/** Ringing, snoozing and dismissing, with what Home Assistant has in its three helpers meanwhile. */
class HassSnoozeTest {
    @get:Rule val serverRule = MockWebServerRule()
    private val server get() = serverRule.server

    private val zone = ZoneId.of("Europe/Stockholm")
    private var now = LocalDateTime.parse("2026-12-25T22:00").atZone(zone) // a Friday
    private val home = FakeHome(NEXT, SKIP, SKIPPED)
    private val store = FakeHassStore()
    private val client = HassClient()
    private val scheduler = FakeScheduler()
    private val log = mutableListOf<String>()
    private var report: SkipReport? = null
    private var handled: Long? = null

    /** As AppSettings.ringing. */
    private var ringing: Alarm? = null

    private val alarms: Alarms = Alarms(
        FakeStore(),
        scheduler,
        object : NoEvents() {
            override fun ring(alarm: Alarm) {
                ringing = alarm
            }
            override fun skipped(alarm: Alarm, at: Long) = skipped.skipped(alarm, at)
            override fun unskipped(alarm: Alarm, at: Long) = skipped.unskipped(alarm, at)
        },
        now = { now },
    )
    private val sync = HassSync({ alarms.all().map { it.whileRinging(ringing) } }, store, client, now = { now.toInstant().toEpochMilli() })
    private val skip = HassSkip(
        alarms::all,
        store,
        client,
        { handled },
        { handled = it },
        { alarm, at -> alarms.skip(alarm.id, at) },
        { alarms.cancelSnooze(it.id) },
        { level, message, _ -> log += "$level $message" },
        { now },
    )
    private val skipped = HassSkipped(alarms::all, { store.config.value }, client, { report }, { report = it })

    private fun seconds(text: String) = LocalDateTime.parse(text).atZone(zone).toEpochSecond()
    private val saturday = seconds("2026-12-26T07:00")
    private val sunday = seconds("2026-12-27T07:00")

    @Before fun prepare() {
        server.dispatcher = home
        store.save(HassConfig(server.url("/").toString(), "secret"))
    }

    private fun contact() = runBlocking {
        now = now.plusSeconds(10)
        skip.check()
        sync.sync()
        skipped.send()
    }

    private fun add(hour: Int = 7, minute: Int = 0, days: Int = Days.EVERY_DAY, publish: Boolean = true): Long {
        val id = runBlocking { alarms.save(Alarm(hour = hour, minute = minute, days = days, publish = publish)).id }
        contact()
        return id
    }

    /** Time passes until alarm [id] rings, as Android was told. */
    private fun ring(id: Long) {
        now = Instant.ofEpochMilli(scheduler.times.remove(id)!!).atZone(zone)
        runBlocking { alarms.fire(id) }
        assertEquals(id, ringing?.id)
        contact()
    }

    /** Returns when it rings again, in epoch seconds. */
    private fun snooze(id: Long): Long {
        val until = runBlocking { alarms.snooze(id, 10) }!!.snoozedUntil!! / 1000
        assertEquals(now.toEpochSecond() + 600, until)
        ringing = null
        contact()
        return until
    }

    /** Also what happens when nobody answers. */
    private fun dismiss() {
        ringing = null
        contact()
    }

    private fun assertNothingSkipped() {
        assertEquals(emptyList<Long>(), home.sent(SKIPPED))
        assertNull(report)
    }

    @Test fun `a snooze is the next alarm, and so is the one after it`() {
        val id = add()
        ring(id)
        val first = snooze(id)
        assertEquals("2026-12-26T07:10:10", LocalDateTime.ofInstant(Instant.ofEpochSecond(first), zone).toString())
        assertEquals(first, home.times[NEXT])
        ring(id)
        assertEquals("while it rings again", first, home.times[NEXT])
        val second = snooze(id)
        assertTrue(second > first)
        assertEquals(second, home.times[NEXT])
        ring(id)
        dismiss()
        assertEquals(sunday, home.times[NEXT])
        assertEquals("nothing in between", listOf(saturday, first, second, sunday), home.sent(NEXT))
        assertNothingSkipped()
    }

    @Test fun `a ringing alarm keeps its time until it is dismissed, or stops by itself`() {
        val id = add()
        ring(id)
        repeat(20) { contact() }
        assertEquals(saturday, home.times[NEXT])
        dismiss()
        assertEquals(sunday, home.times[NEXT])
        assertNothingSkipped()
    }

    @Test fun `without another alarm there is none after it`() {
        val id = add(days = Days.ONCE)
        ring(id)
        assertEquals(saturday, home.times[NEXT])
        val until = snooze(id)
        assertEquals(until, home.times[NEXT])
        ring(id)
        dismiss()
        assertEquals(NO_ALARM, home.times[NEXT])
        assertNothingSkipped()
    }

    @Test fun `after it comes the next one that isn't skipped`() {
        val id = add()
        runBlocking { alarms.skip(id, sunday * 1000) }
        contact()
        ring(id)
        dismiss()
        assertEquals(seconds("2026-12-28T07:00"), home.times[NEXT])
        assertEquals("only the real skip", listOf(sunday), home.sent(SKIPPED))
    }

    @Test fun `another alarm can come before the end of the snooze`() {
        val id = add()
        val other = add(hour = 7, minute = 5)
        ring(id)
        val until = snooze(id)
        assertEquals(saturday + 300, home.times[NEXT])
        ring(other)
        dismiss()
        assertEquals(until, home.times[NEXT])
    }

    @Test fun `ending the snooze in the app moves on`() {
        val id = add()
        ring(id)
        snooze(id)
        runBlocking { alarms.cancelSnooze(id) }
        contact()
        assertEquals(sunday, home.times[NEXT])
        assertNothingSkipped()
    }

    @Test fun `Home Assistant can end a snooze, once`() {
        val id = add()
        ring(id)
        val until = snooze(id)
        home.times[SKIP] = until / 60 * 60 // the seconds don't matter
        contact()
        assertEquals(sunday, home.times[NEXT])
        assertEquals("it doesn't ring", mapOf(id to sunday * 1000), scheduler.times.toMap())
        assertEquals("INFO $SKIP: has Sat 26 Dec 07:10:00. Ends the snooze of 07:00", log.last())
        assertNothingSkipped()

        // The same time again, also with the seconds.
        val sent = home.bodies.size
        for (time in listOf(until / 60 * 60, until, until / 60 * 60)) {
            home.times[SKIP] = time
            contact()
        }
        assertEquals("nothing happens", sent, home.bodies.size)
        assertEquals(mapOf(id to sunday * 1000), scheduler.times.toMap())
    }

    @Test fun `one for once is off after that`() {
        val id = add(days = Days.ONCE)
        ring(id)
        home.times[SKIP] = snooze(id)
        contact()
        assertEquals(NO_ALARM, home.times[NEXT])
        assertEquals(false, runBlocking { alarms.get(id) }!!.enabled)
        assertTrue(scheduler.times.isEmpty())
        assertNothingSkipped()
    }

    @Test fun `another time than that of the snooze doesn't end it`() {
        val id = add()
        ring(id)
        val until = snooze(id)
        for (time in listOf(saturday, until - 60, until + 60)) {
            home.times[SKIP] = time
            contact()
        }
        assertEquals(until, home.times[NEXT])
        assertEquals(until * 1000, scheduler.times[id])
    }

    @Test fun `a snooze goes on when a later day is skipped`() {
        val id = add()
        ring(id)
        val until = snooze(id)
        home.times[SKIP] = sunday
        contact()
        assertEquals(until, home.times[NEXT])
        assertEquals(listOf(sunday), home.sent(SKIPPED))
        ring(id)
        dismiss()
        assertEquals(seconds("2026-12-28T07:00"), home.times[NEXT])
    }

    @Test fun `an alarm that is not for Home Assistant keeps its snooze`() {
        val id = add(publish = false)
        ring(id)
        val until = snooze(id)
        home.times[SKIP] = until
        contact()
        assertEquals(until * 1000, scheduler.times[id])
        assertEquals(emptyList<Long>(), home.sent(NEXT))
    }

    @Test fun `a snooze and an alarm at the same minute both end`() {
        val id = add()
        val other = add(hour = 7, minute = 10)
        ring(id)
        val until = snooze(id)
        assertEquals(saturday + 600, home.times[NEXT])
        home.times[SKIP] = until
        contact()
        assertEquals(sunday, home.times[NEXT])
        assertEquals(mapOf(id to sunday * 1000, other to (sunday + 600) * 1000), scheduler.times.toMap())
        assertEquals("only the alarm that didn't ring", listOf(saturday + 600), home.sent(SKIPPED))
    }
}
