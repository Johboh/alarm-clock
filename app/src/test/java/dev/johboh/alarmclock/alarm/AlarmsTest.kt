package dev.johboh.alarmclock.alarm

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

class AlarmsTest {
    private val stockholm = ZoneId.of("Europe/Stockholm")
    private var now = at("2026-12-24T21:00") // a Thursday

    private val store = FakeStore()
    private val scheduler = FakeScheduler()
    private val android = scheduler.times

    private val rang = mutableListOf<Long>()
    private val missed = mutableListOf<Long>()
    private var changes = 0
    private var lastByUser: Boolean? = null
    private val alarms = Alarms(
        store,
        scheduler,
        object : NoEvents() {
            override fun ring(alarm: Alarm) {
                rang += alarm.id
            }
            override fun missed(alarm: Alarm, at: Long) {
                missed += alarm.id
            }
            override suspend fun changed(byUser: Boolean) {
                changes++
                lastByUser = byUser
            }
        },
        now = { now },
    )

    private fun at(text: String): ZonedDateTime = LocalDateTime.parse(text).atZone(stockholm)
    private fun ms(text: String) = at(text).toInstant().toEpochMilli()

    private fun add(hour: Int, minute: Int, days: Int = Days.ONCE) = runBlocking { alarms.save(Alarm(hour = hour, minute = minute, days = days)) }

    /** Time passes until alarm [id] fires, as Android was told. */
    private fun fire(id: Long, lateMs: Long = 0) = runBlocking {
        now = java.time.Instant.ofEpochMilli(android.remove(id)!! + lateMs).atZone(now.zone)
        alarms.fire(id)
    }

    @Test fun `a new alarm is on, and Android is told`() {
        val alarm = add(7, 0)
        assertEquals(ms("2026-12-25T07:00"), alarm.nextAt)
        assertEquals(mapOf(alarm.id to alarm.nextAt), android.toMap())
        assertEquals(1, changes)
    }

    @Test fun `an alarm that was interrupted by a restart rings again`() = runBlocking {
        val daily = add(7, 0, Days.EVERY_DAY)
        fire(daily.id)
        now = now.plusMinutes(5)
        alarms.ringAgain(daily)
        alarms.reschedule()
        assertEquals("once more, and only once", listOf(daily.id, daily.id), rang)
        assertEquals(mapOf(daily.id to ms("2026-12-26T07:00")), android.toMap())

        // One for once is off by then.
        val once = add(8, 0)
        fire(once.id)
        alarms.ringAgain(once)
        assertEquals(listOf(once.id, once.id), rang.drop(2))
        assertTrue(missed.isEmpty())
    }

    @Test fun `it doesn't if that is long ago, or it was answered`() = runBlocking {
        val daily = add(7, 0, Days.EVERY_DAY)
        fire(daily.id)
        now = now.plusMinutes(31)
        alarms.ringAgain(daily)
        assertEquals(listOf(daily.id), rang)
        assertEquals(listOf(daily.id), missed)

        now = at("2026-12-26T06:59")
        val saturday = alarms.get(daily.id)!!
        fire(daily.id)
        alarms.snooze(daily.id, 10)
        alarms.ringAgain(saturday)
        alarms.delete(daily.id)
        alarms.ringAgain(saturday)
        assertEquals(listOf(daily.id, daily.id), rang)
        assertEquals(listOf(daily.id), missed)
    }

    @Test fun `once rings and turns itself off`() {
        val id = add(7, 0).id
        fire(id)
        assertEquals(listOf(id), rang)
        val after = runBlocking { alarms.get(id)!! }
        assertFalse(after.enabled)
        assertNull(after.nextAt)
        assertTrue(android.isEmpty())
    }

    @Test fun `weekdays ring on Friday and then on Monday`() {
        val id = add(7, 0, Days.WEEKDAYS).id
        fire(id)
        assertEquals(listOf(id), rang)
        assertEquals(ms("2026-12-28T07:00"), android[id])
        fire(id)
        assertEquals(ms("2026-12-29T07:00"), android[id])
        assertEquals(2, rang.size)
    }

    @Test fun `an alarm that comes a moment early rings, and only once`() {
        val id = add(7, 0, Days.EVERY_DAY).id
        fire(id, lateMs = -500)
        assertEquals(listOf(id), rang)
        assertEquals(ms("2026-12-26T07:00"), android[id])
    }

    @Test fun `an alarm that comes much too early is set again`() {
        val id = add(7, 0, Days.EVERY_DAY).id
        fire(id, lateMs = -60_000)
        assertTrue(rang.isEmpty())
        assertEquals(ms("2026-12-25T07:00"), android[id])
    }

    @Test fun `an alarm does not ring twice, or after it was turned off or deleted`() = runBlocking {
        val id = add(7, 0, Days.EVERY_DAY).id
        fire(id)
        alarms.fire(id)
        assertEquals(1, rang.size)

        alarms.setEnabled(id, false)
        assertTrue(android.isEmpty())
        now = now.plusDays(1)
        alarms.fire(id)
        alarms.delete(id)
        alarms.fire(id)
        assertEquals(1, rang.size)
    }

    @Test fun `turned on again it starts from now`() = runBlocking {
        val id = add(7, 0).id
        alarms.setEnabled(id, false)
        now = at("2026-12-30T12:00")
        assertEquals(ms("2026-12-31T07:00"), alarms.setEnabled(id, true)?.nextAt)
    }

    @Test fun `snooze rings again, and an alarm for once is then over`() = runBlocking {
        val id = add(7, 0).id
        fire(id)
        val snoozed = alarms.snooze(id, 10)!!
        assertTrue(snoozed.enabled && snoozed.snoozed)
        assertEquals(ms("2026-12-25T07:10"), android[id])
        fire(id)
        assertEquals(2, rang.size)
        val after = alarms.get(id)!!
        assertFalse(after.enabled || after.snoozed)
        assertTrue(android.isEmpty())
    }

    @Test fun `snooze does not move a repeating alarm`() = runBlocking {
        val id = add(7, 0, Days.EVERY_DAY).id
        fire(id)
        alarms.snooze(id, 10)
        assertEquals(ms("2026-12-25T07:10"), android[id])
        fire(id)
        assertEquals(ms("2026-12-26T07:00"), android[id])
    }

    @Test fun `a snooze leaves the ordinary time as it was`() = runBlocking {
        val daily = add(7, 0, Days.EVERY_DAY).id
        val once = add(7, 0).id
        fire(daily)
        fire(once)
        assertEquals(ms("2026-12-26T07:00"), alarms.snooze(daily, 10)!!.nextAt)
        assertNull(alarms.snooze(once, 10)!!.nextAt)
        assertEquals("not a change of the user's plans", false, lastByUser)
        // A restart in the middle of it.
        android.clear()
        now = at("2026-12-25T07:05")
        alarms.reschedule()
        assertEquals(mapOf(daily to ms("2026-12-25T07:10"), once to ms("2026-12-25T07:10")), android.toMap())
        assertEquals(ms("2026-12-26T07:00"), alarms.get(daily)!!.nextAt)
    }

    /** The skipped times of alarm [id] that are to come. */
    private suspend fun skipped(id: Long) = alarms.get(id)!!.skippedTimes(now.toInstant().toEpochMilli(), now.zone)

    @Test fun `skipping leaves out one time`() = runBlocking {
        val id = add(7, 0, Days.WEEKDAYS).id
        val alarm = alarms.skip(id, ms("2026-12-25T07:00"))!!
        assertEquals(listOf(ms("2026-12-25T07:00")), alarm.skippedTimes(ms("2026-12-25T06:59"), stockholm))
        assertEquals(emptyList<Long>(), alarm.skippedTimes(ms("2026-12-25T07:00"), stockholm))
        assertEquals(ms("2026-12-28T07:00"), android[id])
        assertEquals(true, lastByUser)

        // A second tap on the same button changes nothing.
        assertNull(alarms.skip(id, ms("2026-12-25T07:00")))
        fire(id)
        assertEquals(ms("2026-12-29T07:00"), android[id])
        assertEquals(1, rang.size)
        assertEquals(emptyList<Long>(), alarms.get(id)!!.skippedDays)
    }

    @Test fun `any time to come can be skipped, and several`() = runBlocking {
        val id = add(7, 0, Days.EVERY_DAY).id
        alarms.skip(id, ms("2026-12-26T07:00"))
        assertEquals("tomorrow it still rings", ms("2026-12-25T07:00"), android[id])
        alarms.skip(id, ms("2026-12-25T07:00"))
        assertEquals(listOf(ms("2026-12-25T07:00"), ms("2026-12-26T07:00")), skipped(id))
        assertEquals(ms("2026-12-27T07:00"), android[id])

        // After the first has passed the second still counts.
        now = at("2026-12-25T12:00")
        alarms.reschedule()
        assertEquals(listOf(ms("2026-12-26T07:00")), skipped(id))
        assertEquals(ms("2026-12-27T07:00"), android[id])
        fire(id)
        assertEquals(ms("2026-12-28T07:00"), android[id])
    }

    @Test fun `a time after the next one is skipped when it comes to that`() = runBlocking {
        val id = add(7, 0, Days.EVERY_DAY).id
        alarms.skip(id, ms("2026-12-26T07:00"))
        fire(id)
        assertEquals(listOf(id), rang)
        assertEquals(ms("2026-12-27T07:00"), android[id])
    }

    @Test fun `a time at which the alarm doesn't ring can't be skipped`() = runBlocking {
        val id = add(7, 0, Days.WEEKDAYS).id
        assertNull("on a Saturday", alarms.skip(id, ms("2026-12-26T07:00")))
        assertNull("at another time", alarms.skip(id, ms("2026-12-25T07:01")))
        assertNull("in the past", alarms.skip(id, ms("2026-12-24T07:00")))
        assertEquals(ms("2026-12-25T07:00"), android[id])
        alarms.setEnabled(id, false)
        assertNull("when it is off", alarms.skip(id, ms("2026-12-25T07:00")))
    }

    @Test fun `a skip can be undone`() = runBlocking {
        val id = add(7, 0, Days.WEEKDAYS).id
        alarms.skip(id, ms("2026-12-25T07:00"))
        alarms.skip(id, ms("2026-12-28T07:00"))
        assertEquals(ms("2026-12-25T07:00"), alarms.unskip(id, ms("2026-12-25T07:00"))!!.nextAt)
        assertEquals(ms("2026-12-25T07:00"), android[id])
        assertEquals("the other one stays", listOf(ms("2026-12-28T07:00")), skipped(id))
        assertNull("nothing to undo", alarms.unskip(id, ms("2026-12-25T07:00")))
    }

    @Test fun `skipping an alarm for once turns it off`() = runBlocking {
        val id = add(7, 0).id
        assertFalse(alarms.skip(id, ms("2026-12-25T07:00"))!!.enabled)
        assertTrue(android.isEmpty())
    }

    @Test fun `a skip that comes too late does not take the next time`() = runBlocking {
        val id = add(7, 0, Days.EVERY_DAY).id
        fire(id)
        assertNull(alarms.skip(id, ms("2026-12-25T07:00")))
        assertEquals(ms("2026-12-26T07:00"), android[id])
    }

    @Test fun `a skip survives a restart, a new name and another time zone, but not another time`() = runBlocking {
        val id = add(7, 0, Days.EVERY_DAY).id
        val skipped = alarms.skip(id, ms("2026-12-25T07:00"))!!
        alarms.reschedule()
        assertEquals(skipped, alarms.get(id))
        alarms.save(skipped.copy(label = "Work"))
        assertEquals(ms("2026-12-26T07:00"), android[id])

        now = now.withZoneSameInstant(ZoneId.of("America/New_York"))
        alarms.reschedule()
        assertEquals(ZonedDateTime.parse("2026-12-26T07:00-05:00").toInstant().toEpochMilli(), android[id])
        assertEquals(listOf(ZonedDateTime.parse("2026-12-25T07:00-05:00").toInstant().toEpochMilli()), skipped(id))
        now = now.withZoneSameInstant(stockholm)

        alarms.save(skipped.copy(hour = 8))
        assertEquals(ms("2026-12-25T08:00"), android[id])
    }

    @Test fun `turning it off and on ends a skip`() = runBlocking {
        val id = add(7, 0, Days.EVERY_DAY).id
        alarms.skip(id, ms("2026-12-25T07:00"))
        assertEquals(emptyList<Long>(), alarms.setEnabled(id, false)!!.skippedDays)
        assertEquals(ms("2026-12-25T07:00"), alarms.setEnabled(id, true)!!.nextAt)
    }

    @Test fun `a skipped day when the clock changes`() = runBlocking {
        now = at("2027-03-26T12:00") // summer time starts on Sunday 28 March, 02:00
        val id = add(2, 30, Days.EVERY_DAY).id
        val shifted = ZonedDateTime.parse("2027-03-28T03:30+02:00").toInstant().toEpochMilli()
        alarms.skip(id, shifted)
        assertEquals(listOf(shifted), skipped(id))
        alarms.skip(id, ms("2027-03-27T02:30"))
        assertEquals(ms("2027-03-29T02:30"), android[id])
    }

    @Test fun `the user's order is kept, and new alarms come last`() = runBlocking {
        val (a, b, c) = List(3) { add(7, it).id }
        alarms.reorder(listOf(c, a, b))
        assertEquals(listOf(c, a, b), alarms.all().map { it.id })
        alarms.save(alarms.get(c)!!.copy(hour = 9))
        alarms.setEnabled(a, false)
        val d = add(6, 0).id
        assertEquals(listOf(c, a, b, d), alarms.all().map { it.id })
    }

    @Test fun `alarms from a backup are set, but old ones are not missed`() = runBlocking {
        val once = add(7, 0).id
        val daily = add(7, 0, Days.EVERY_DAY).id
        val later = add(8, 0, Days.EVERY_DAY).id
        android.clear()
        now = at("2026-12-25T07:10")
        alarms.reschedule(restored = true)
        assertTrue(rang.isEmpty() && missed.isEmpty())
        assertFalse(alarms.get(once)!!.enabled)
        assertEquals(mapOf(daily to ms("2026-12-26T07:00"), later to ms("2026-12-25T08:00")), android.toMap())
    }

    @Test fun `ending a snooze`() = runBlocking {
        val once = add(7, 0).id
        val daily = add(7, 0, Days.EVERY_DAY).id
        fire(once)
        fire(daily)
        alarms.snooze(once, 10)
        alarms.snooze(daily, 10)
        alarms.cancelSnooze(once)
        alarms.cancelSnooze(daily)
        assertEquals(mapOf(daily to ms("2026-12-26T07:00")), android.toMap())
        assertFalse(alarms.get(once)!!.enabled)
        assertNull("not snoozed", alarms.cancelSnooze(daily))
    }

    @Test fun `snoozing an alarm that was deleted while it rang`() = runBlocking {
        val id = add(7, 0).id
        fire(id)
        alarms.delete(id)
        assertNull(alarms.snooze(id, 10))
        assertTrue(android.isEmpty())
    }

    @Test fun `editing ends a snooze`() = runBlocking {
        val id = add(7, 0, Days.EVERY_DAY).id
        fire(id)
        val edited = alarms.save(alarms.snooze(id, 10)!!.copy(hour = 8))
        assertFalse(edited.snoozed)
        assertEquals(ms("2026-12-25T08:00"), android[id])
    }

    @Test fun `after a restart every alarm is set again`() = runBlocking {
        val on = add(7, 0, Days.EVERY_DAY).id
        val off = add(8, 0).id
        alarms.setEnabled(off, false)
        val snoozed = add(21, 0, Days.EVERY_DAY).id
        now = at("2026-12-25T21:00")
        val before = alarms.get(on)
        fire(snoozed)
        alarms.snooze(snoozed, 10)
        // The first one came due on the way: that is another test.
        alarms.save(before!!)
        android.clear()

        alarms.reschedule()
        assertEquals(mapOf(on to ms("2026-12-26T07:00"), snoozed to ms("2026-12-25T21:10")), android.toMap())
    }

    @Test fun `a restart at the time of an alarm still rings it`() = runBlocking {
        val id = add(7, 0, Days.EVERY_DAY).id
        android.clear()
        now = at("2026-12-25T07:03")
        alarms.reschedule()
        assertEquals(listOf(id), rang)
        assertEquals(ms("2026-12-26T07:00"), android[id])
        // Android's own alarm, if it comes after all.
        alarms.fire(id)
        assertEquals(1, rang.size)
    }

    @Test fun `an alarm from when the phone was off is missed, not rung`() = runBlocking {
        val once = add(7, 0).id
        val daily = add(7, 0, Days.EVERY_DAY).id
        now = at("2026-12-25T10:00")
        alarms.reschedule()
        assertTrue(rang.isEmpty())
        assertEquals(listOf(once, daily), missed)
        assertFalse(alarms.get(once)!!.enabled)
        assertEquals(ms("2026-12-26T07:00"), android[daily])
    }

    @Test fun `in another time zone it rings at the same time of day`() = runBlocking {
        val id = add(7, 0, Days.EVERY_DAY).id
        now = now.withZoneSameInstant(ZoneId.of("America/New_York"))
        alarms.reschedule()
        assertEquals(ZonedDateTime.parse("2026-12-25T07:00-05:00").toInstant().toEpochMilli(), android[id])
    }

    @Test fun `a clock that is set back moves the alarm`() = runBlocking {
        val id = add(7, 0, Days.EVERY_DAY).id
        now = at("2026-12-24T05:00")
        alarms.reschedule()
        assertEquals(ms("2026-12-24T07:00"), android[id])
    }

    @Test fun `the log tells what happened, and when`() = runBlocking {
        val log = mutableListOf<String>()
        // The times in the log are those of the phone.
        now = now.withZoneSameLocal(ZoneId.systemDefault())
        val alarms = Alarms(store, scheduler, NoEvents(), { level, message, _ -> log += "$level $message" }, now = { now })
        val id = alarms.save(Alarm(hour = 6, minute = 45, label = "Work", days = Days.EVERY_DAY, publish = true)).id
        assertEquals("INFO 06:45 Work: added. Every day, for Home Assistant. Rings Fri 25 Dec 06:45", log.last())
        alarms.skip(id, store.get(id)!!.nextAt!!)
        assertEquals("INFO 06:45 Work: skips Fri 25 Dec 06:45. Rings Sat 26 Dec 06:45", log.last())
        alarms.unskip(id, store.get(id)!!.skippedTimes(0).single())
        assertEquals("INFO 06:45 Work: doesn't skip Fri 25 Dec 06:45 after all. Rings Fri 25 Dec 06:45", log.last())

        suspend fun fire(late: Long) {
            now = java.time.Instant.ofEpochMilli(android[id]!! + late).atZone(now.zone)
            alarms.fire(id)
        }
        fire(late = 120)
        assertEquals("INFO 06:45 Work: rings, 120 ms after its time", log.last())
        alarms.snooze(id, 10)
        assertEquals("INFO 06:45 Work: snoozed until Fri 25 Dec 06:55", log.last())
        fire(late = 90_000)
        assertEquals("WARN 06:45 Work: rings 1 min late, after a snooze. It was set for Fri 25 Dec 06:55", log.last())
        fire(late = 3 * 60 * 60_000L)
        assertTrue(log.last(), log.last().startsWith("ERROR 06:45 Work: missed. It was set for Sat 26 Dec 06:45, 3 h ago."))
        alarms.reschedule()
        assertEquals("INFO Set again: 1 alarm. Next: 06:45 Work, Sun 27 Dec 06:45", log.last())
        alarms.fire(id)
        assertEquals("WARN 06:45 Work: Android started it, but it isn't time. Rings Sun 27 Dec 06:45", log.last())
        alarms.delete(id)
        assertEquals("INFO 06:45 Work: deleted", log.last())
    }
}
