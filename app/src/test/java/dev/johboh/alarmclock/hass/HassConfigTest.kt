package dev.johboh.alarmclock.hass

import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.alarm.Days
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class HassConfigTest {
    @Test fun addresses() {
        for ((typed, url) in listOf(
            "homeassistant.local" to "http://homeassistant.local:8123/",
            " 192.168.1.10 " to "http://192.168.1.10:8123/",
            "192.168.1.10:80" to "http://192.168.1.10/",
            "[fd00::1]" to "http://[fd00::1]:8123/",
            "http://ha.lan" to "http://ha.lan/",
            "http://ha.lan:8123/" to "http://ha.lan:8123/",
            "https://ha.example.com" to "https://ha.example.com/",
            "https://example.com/ha/" to "https://example.com/ha",
        )) {
            assertEquals(typed, url, HassConfig(address = typed).url?.toString())
        }
        for (typed in listOf("", " ", "not an address", "ftp://ha.lan", "http://")) assertNull(typed, HassConfig(address = typed).url)
    }

    @Test fun `names are made into entity ids`() {
        for (typed in listOf("next_alarm", " Next alarm ", "input_datetime.next_alarm", "Input_Datetime.Next-Alarm")) {
            assertEquals(typed, "input_datetime.next_alarm", HassConfig.entity(typed))
        }
        assertEquals("", HassConfig.entity(" "))
        assertTrue(HassConfig.isEntity("input_datetime.alarm_2"))
        for (id in listOf("", "sensor.next_alarm", "input_datetime.", "input_datetime.a.b", "input_datetime.vägg")) assertFalse(id, HassConfig.isEntity(id))
    }

    private val config = HassConfig("ha.lan", "token", entityId = "input_datetime.all")

    private fun alarm(nextAt: Long?, publish: Boolean = true, entity: String = "") =
        Alarm(hour = 7, minute = 0, enabled = nextAt != null, publish = publish, entityId = entity, nextAt = nextAt)

    @Test fun `each helper gets the first of its alarms that are on`() {
        assertEquals(emptyMap<String, Long>(), timesToPublish(listOf(alarm(1_000_000, publish = false)), config, now = 0))
        assertEquals(
            mapOf("input_datetime.all" to 2_000L, "input_datetime.own" to 1_500L, "input_datetime.off" to NO_ALARM),
            timesToPublish(
                listOf(
                    alarm(3_000_000),
                    alarm(1_000_000, publish = false),
                    alarm(1_500_000, entity = "input_datetime.own"),
                    alarm(2_000_000),
                    alarm(null, entity = "input_datetime.off"),
                    alarm(null),
                ),
                config,
                now = 0,
            ),
        )
    }

    @Test fun `a helper that no alarm uses any more gets none`() {
        assertEquals(
            mapOf("input_datetime.all" to 1_000L, "input_datetime.old" to NO_ALARM),
            timesToPublish(listOf(alarm(1_000_000)), config, now = 0, known = setOf("input_datetime.old", "input_datetime.all")),
        )
    }

    @Test fun `the list says which alarm Home Assistant has`() {
        val first = alarm(1_000_000)
        val second = alarm(2_000_000)
        val own = alarm(3_000_000, entity = "input_datetime.own")
        val off = alarm(null)
        val other = alarm(500_000, publish = false)
        val all = listOf(first, second, own, off, other)
        fun states(config: HassConfig, vararg status: Pair<String, HassStatus>) = all.map { publishState(it, all, config, mapOf(*status), now = 0) }
        assertEquals(
            listOf(PublishState.SENT, PublishState.LATER, PublishState.NOT_YET, PublishState.OFF, null),
            states(config, "input_datetime.all" to HassStatus(sent = 1_000), "input_datetime.own" to HassStatus(sent = 9)),
        )
        // The time of the second, from before the first was set: that one isn't the next any more.
        assertEquals(
            listOf(PublishState.NOT_YET, PublishState.LATER),
            states(config, "input_datetime.all" to HassStatus(sent = 2_000)).take(2),
        )
        // Without contact nobody knows, even if it had the right time.
        assertEquals(
            listOf(PublishState.FAILED, PublishState.FAILED, PublishState.NOT_YET, PublishState.OFF, null),
            states(config, "input_datetime.all" to HassStatus(sent = 1_000, error = "No")),
        )
        assertEquals(
            listOf(PublishState.FAILED, PublishState.FAILED, PublishState.FAILED, PublishState.OFF, null),
            states(config.copy(token = ""), "input_datetime.all" to HassStatus(sent = 1_000)),
        )
    }

    @Test fun `an error only matters where the time is wrong`() {
        val alarms = listOf(alarm(1_000_000), alarm(3_000_000, entity = "input_datetime.own"))
        val status = mapOf(
            "input_datetime.all" to HassStatus(sent = 1_000, error = "No contact"),
            "input_datetime.own" to HassStatus(sent = 9, error = "No such sensor"),
            "input_datetime.old" to HassStatus(sent = 5, error = "No contact"),
        )
        assertEquals(listOf("No such sensor", "No contact"), publishErrors(alarms, config, status, now = 0))
        assertEquals(emptyList<String>(), publishErrors(alarms, config, status - "input_datetime.own" - "input_datetime.old", now = 0))
    }

    @Test fun `the sensor for skipping has a name from the start, and can be left out`() {
        assertEquals("input_datetime.skip_alarm_at", HassConfig().skipEntityId)
        assertEquals("input_datetime.skip_alarm_at", HassConfig.entity(" Skip alarm at"))
        assertEquals("", HassConfig.entity(" "))
    }

    @Test fun `a snooze is not published`() {
        assertEquals(mapOf("input_datetime.all" to 5_000L), timesToPublish(listOf(alarm(5_000_000).copy(snoozedUntil = 1_000_000)), config, now = 0))
        val once = alarm(null).copy(enabled = true, snoozedUntil = 1_000_000)
        assertEquals(mapOf("input_datetime.all" to NO_ALARM), timesToPublish(listOf(once), config, now = 0))
    }

    @Test fun `a skipped alarm makes way at once, or after its time, as set`() {
        val zone = ZoneId.systemDefault()
        fun ms(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
        val skipped = ms("2026-12-26T07:00")
        val next = ms("2026-12-28T07:00")
        val days = listOf("2026-12-26", "2026-12-27").map { LocalDate.parse(it).toEpochDay() }
        val alarms = listOf(Alarm(hour = 7, minute = 0, days = Days.EVERY_DAY, publish = true, nextAt = next, skippedDays = days))
        fun time(atOnce: Boolean, now: Long) = timesToPublish(alarms, config.copy(skipAtOnce = atOnce), now)["input_datetime.all"]!! * 1000
        assertEquals(next, time(atOnce = true, now = ms("2026-12-25T12:00")))
        assertEquals(skipped, time(atOnce = false, now = ms("2026-12-25T12:00")))
        // Held for as long as if it had rung, and then it is the turn of the second.
        assertEquals(skipped, time(atOnce = false, now = skipped + 30_000))
        assertEquals(ms("2026-12-27T07:00"), time(atOnce = false, now = skipped + HassSync.HOLD_MS))
        assertEquals(next, time(atOnce = false, now = ms("2026-12-27T07:00") + HassSync.HOLD_MS))
    }

    @Test fun `the time of a ringing alarm is held for a while`() {
        assertEquals(HassSync.HOLD_MS, HassSync.holdFor(rangAt = 1_000, now = 1_000))
        assertEquals(HassSync.HOLD_MS - 20_000, HassSync.holdFor(rangAt = 1_000, now = 21_000))
        assertEquals(0, HassSync.holdFor(rangAt = 1_000, now = 500_000))
        assertEquals(0, HassSync.holdFor(rangAt = 0, now = 1_800_000_000_000))
        // The clock was set back.
        assertEquals(0, HassSync.holdFor(rangAt = 500_000, now = 1_000))
    }
}
