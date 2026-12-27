package dev.johboh.alarmclock.hass

import dev.johboh.alarmclock.alarm.Alarm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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

    @Test fun `only the full name of a date and time sensor is right`() {
        assertNull(HassConfig.entityMistake("input_datetime.next_alarm"))
        for (id in listOf("", "Next alarm", "next_alarm", "input_datetime", "input_datetime.")) assertTrue(id, "full name" in HassConfig.entityMistake(id)!!)
        for (id in listOf("sensor.next_alarm", "input_text.next_alarm")) assertTrue(id, "another type" in HassConfig.entityMistake(id)!!)
        for (id in listOf("input_datetime.Next", "input_datetime.a.b", "input_datetime.next alarm")) assertTrue(id, "small letters" in HassConfig.entityMistake(id)!!)
        assertTrue(HassConfig.isEntity("input_datetime.alarm_2"))
        for (id in listOf("", "sensor.next_alarm", "input_datetime.", "input_datetime.a.b", "input_datetime.vägg")) assertFalse(id, HassConfig.isEntity(id))
    }

    private val config = HassConfig("ha.lan", "token", entityId = "input_datetime.all")

    private fun alarm(nextAt: Long?, publish: Boolean = true, entity: String = "") =
        Alarm(hour = 7, minute = 0, enabled = nextAt != null, publish = publish, entityId = entity, nextAt = nextAt)

    @Test fun `each helper gets the first of its alarms that are on`() {
        assertEquals(emptyMap<String, Long>(), timesToPublish(listOf(alarm(1_000_000, publish = false)), config))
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
            ),
        )
    }

    @Test fun `a helper that no alarm uses any more gets none`() {
        assertEquals(
            mapOf("input_datetime.all" to 1_000L, "input_datetime.old" to NO_ALARM),
            timesToPublish(listOf(alarm(1_000_000)), config, known = setOf("input_datetime.old", "input_datetime.all")),
        )
    }

    @Test fun `the list says which alarm Home Assistant has`() {
        val first = alarm(1_000_000)
        val second = alarm(2_000_000)
        val own = alarm(3_000_000, entity = "input_datetime.own")
        val off = alarm(null)
        val other = alarm(500_000, publish = false)
        val all = listOf(first, second, own, off, other)
        fun states(config: HassConfig, vararg status: Pair<String, HassStatus>) = all.map { publishState(it, all, config, mapOf(*status)) }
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
        // Not a failure: nothing was tried.
        assertEquals(
            listOf(PublishState.NOT_SET_UP, PublishState.NOT_SET_UP, PublishState.NOT_SET_UP, PublishState.OFF, null),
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
        assertEquals(listOf("No such sensor", "No contact"), publishErrors(alarms, config, status))
        assertEquals(emptyList<String>(), publishErrors(alarms, config, status - "input_datetime.own" - "input_datetime.old"))
    }

    @Test fun `the sensors for skipping can be left out, but are not used for anything else`() {
        assertEquals("input_datetime.skip_alarm_at", HassConfig().skipEntityId)
        assertEquals("input_datetime.skipped_alarm", HassConfig().skippedEntityId)
        assertTrue(HassConfig().skippingOk)
        assertTrue(HassConfig(skipEntityId = "", skippedEntityId = "").skippingOk)
        assertFalse(HassConfig(skipEntityId = "sensor.skip").skippingOk)
        assertFalse(HassConfig(skippedEntityId = "sensor.skipped").skippingOk)
        assertFalse(HassConfig(skipEntityId = HassConfig.DEFAULT_ENTITY).skippingOk)
        assertFalse(HassConfig(skippedEntityId = HassConfig.DEFAULT_ENTITY).skippingOk)
        assertFalse(HassConfig(skippedEntityId = HassConfig.DEFAULT_SKIP_ENTITY).skippingOk)
    }

    @Test fun `the end of a snooze is the next time, as it rings then`() {
        val snoozed = alarm(5_000_000).copy(snoozedUntil = 1_000_000)
        assertEquals(mapOf("input_datetime.all" to 1_000L), timesToPublish(listOf(snoozed), config))
        val once = alarm(null).copy(enabled = true, snoozedUntil = 1_000_000)
        assertEquals(mapOf("input_datetime.all" to 1_000L), timesToPublish(listOf(once), config))
        assertEquals(PublishState.SENT, publishState(once, listOf(once), config, mapOf("input_datetime.all" to HassStatus(sent = 1_000))))
        // Unless another one rings before that.
        assertEquals(mapOf("input_datetime.all" to 900L), timesToPublish(listOf(snoozed, alarm(900_000)), config))
    }

    @Test fun `a ringing alarm keeps its time`() {
        val before = alarm(1_000_000).copy(id = 1)
        val stored = before.copy(nextAt = 9_000_000)
        val other = alarm(5_000_000).copy(id = 2)
        assertEquals(1_000_000L, stored.whileRinging(before).ringsAt)
        assertEquals("rang after a snooze", 1_500_000L, stored.whileRinging(stored.copy(snoozedUntil = 1_500_000)).ringsAt)
        assertEquals("was for once", 1_000_000L, stored.copy(enabled = false, nextAt = null).whileRinging(before).ringsAt)
        assertEquals(other, other.whileRinging(before))
        assertEquals(stored, stored.whileRinging(null))
    }

    @Test fun `the time of a ringing alarm is held for a while`() {
        assertEquals(HassSync.HOLD_MS, HassSync.holdFor(rangAt = 1_000, now = 1_000))
        assertEquals(HassSync.HOLD_MS - 2_000, HassSync.holdFor(rangAt = 1_000, now = 3_000))
        assertEquals(0, HassSync.holdFor(rangAt = 1_000, now = 500_000))
        assertEquals(0, HassSync.holdFor(rangAt = 0, now = 1_800_000_000_000))
        // The clock was set back.
        assertEquals(0, HassSync.holdFor(rangAt = 500_000, now = 1_000))
    }
}
