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

    @Test fun `names are made into entity ids`() {
        for (typed in listOf("next_alarm", " Next alarm ", "input_datetime.next_alarm", "Input_Datetime.Next-Alarm")) {
            assertEquals(typed, "input_datetime.next_alarm", HassConfig.entity(typed))
        }
        assertEquals("", HassConfig.entity(" "))
        assertTrue(HassConfig.isEntity("input_datetime.alarm_2"))
        for (id in listOf("", "sensor.next_alarm", "input_datetime.", "input_datetime.a.b", "input_datetime.vägg")) assertFalse(id, HassConfig.isEntity(id))
    }

    private val config = HassConfig(entityId = "input_datetime.all")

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
        val status = mapOf("input_datetime.all" to HassStatus(sent = 1_000), "input_datetime.own" to HassStatus(sent = 9, error = "No"))
        assertEquals(
            listOf(PublishState.SENT, PublishState.LATER, PublishState.NOT_YET, PublishState.OFF, null),
            all.map { publishState(it, all, config, status) },
        )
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
