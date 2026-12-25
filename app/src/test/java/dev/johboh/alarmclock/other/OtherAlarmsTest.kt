package dev.johboh.alarmclock.other

import dev.johboh.alarmclock.hass.HassSync
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val OWN = "own"
private const val CLOCK = "clock"
private const val SLEEP = "sleep"
private const val MINUTE = 60_000L

class OtherAlarmsTest {
    private val store = object : OtherStore {
        override var state = OtherState(boot = 1)
    }
    private var next: NextAlarm? = null
    private var boot = 1
    private var now = 1_800_000_000_000
    private val log = mutableListOf<String>()
    private var others = create()

    private fun create() = OtherAlarms(store, { next }, OWN, { boot }, { "The $it" }, { _, message, _ -> log += message }, { now })

    /** Android shows an alarm of [app] in [minutes]. */
    private fun shows(app: String, minutes: Int): Boolean {
        next = NextAlarm(app, now + minutes * MINUTE)
        return others.look()
    }

    private fun showsNothing(): Boolean {
        next = null
        return others.look()
    }

    /** "clock 30", or "clock 30?" if it is only remembered. */
    private fun list() = others.alarms.value.map { "${it.app} ${(it.at - now) / MINUTE}" + if (it.isNext) "" else "?" }

    @Test fun `the next alarm is there until Android shows none`() {
        assertTrue(shows(CLOCK, 30))
        assertEquals(listOf("clock 30"), list())
        assertFalse("nothing new", others.look())
        assertTrue(showsNothing())
        assertEquals(emptyList<String>(), list())
        assertEquals(2, log.size)
        assertTrue(log[0], log[0].startsWith("The clock (clock) has an alarm at "))
        assertTrue(log[1], log[1].endsWith(" any more"))
    }

    @Test fun `the alarms of this app are not among them`() {
        assertFalse(shows(OWN, 30))
        assertEquals(emptyList<String>(), list())
    }

    @Test fun `an alarm is remembered behind an earlier one, of this app or another`() {
        shows(CLOCK, 30)
        assertTrue(shows(OWN, 20))
        assertEquals(listOf("clock 30?"), list())
        shows(SLEEP, 10)
        assertEquals(listOf("sleep 10", "clock 30?"), list())
        // Also after the app was started again.
        others = create()
        assertEquals(listOf("sleep 10", "clock 30?"), list())
    }

    @Test fun `it is gone when a later one is next`() {
        shows(CLOCK, 30)
        shows(OWN, 20)
        shows(OWN, 30)
        assertEquals("at the same time it can be there", listOf("clock 30?"), list())
        shows(OWN, 31)
        assertEquals(emptyList<String>(), list())
        shows(CLOCK, 20)
        shows(SLEEP, 40)
        assertEquals(listOf("sleep 40"), list())
    }

    @Test fun `an alarm that was moved is not there twice`() {
        shows(CLOCK, 30)
        shows(CLOCK, 20)
        assertEquals(listOf("clock 20"), list())
        shows(CLOCK, 40)
        assertEquals(listOf("clock 40"), list())
    }

    @Test fun `one that rings stays for a moment, for Home Assistant`() {
        shows(CLOCK, 1)
        val at = now + MINUTE
        assertEquals(listOf(at + HassSync.HOLD_MS), others.checks(setOf(CLOCK)).filter { it > now })
        now = at
        // The next day of it.
        next = NextAlarm(CLOCK, now + 24 * 60 * MINUTE)
        others.look()
        assertEquals(listOf(at, next!!.at), others.alarms.value.map { it.at })
        assertEquals("nothing is gone", 2, log.size)
        now = at + HassSync.HOLD_MS - 1
        assertFalse(others.look())
        now = at + HassSync.HOLD_MS
        assertTrue(others.look())
        assertEquals(listOf(next!!.at), others.alarms.value.map { it.at })
    }

    @Test fun `an app stays known when its alarm is turned off`() {
        shows(CLOCK, 30)
        showsNothing()
        assertEquals(setOf(CLOCK), others.apps.value)
        shows(OtherAlarm.UNNAMED, 30)
        shows(OWN, 40)
        assertEquals("only with a name", setOf(CLOCK), create().apps.value)
    }

    @Test fun `an alarm that is turned off is gone at once, also just after the app was installed or the phone started`() {
        store.state = OtherState()
        others = create()
        shows(CLOCK, 30)
        showsNothing()
        assertEquals(emptyList<String>(), list())
        shows(CLOCK, 30)
        boot = 2
        showsNothing()
        assertEquals("not set again yet", listOf("clock 30?"), list())
        shows(CLOCK, 30)
        shows(OWN, 40)
        assertEquals(emptyList<String>(), list())
    }

    @Test fun `a restart doesn't lose alarms that are not set again yet`() {
        shows(CLOCK, 60)
        boot = 2
        showsNothing()
        assertEquals(listOf("clock 60?"), list())
        assertTrue("it looks again when they should be", now + OtherAlarms.SETTLE_MS in others.checks(emptySet()))
        // One is early.
        shows(SLEEP, 90)
        assertEquals(listOf("clock 60?", "sleep 90"), list())
        now += OtherAlarms.SETTLE_MS
        others.look()
        assertEquals("clock didn't set it again", listOf("sleep 87"), list())
    }

    @Test fun `after a restart an alarm is next again`() {
        shows(CLOCK, 60)
        boot = 2
        showsNothing()
        shows(CLOCK, 60)
        now += OtherAlarms.SETTLE_MS
        others.look()
        assertEquals(listOf("clock 57"), list())
    }

    @Test fun `with the clock set back a restart is over too`() {
        shows(CLOCK, 60)
        boot = 2
        showsNothing()
        now -= 60 * MINUTE
        others.look()
        assertEquals(emptyList<String>(), list())
    }

    @Test fun `an app without a name is one like the others`() {
        shows(OtherAlarm.UNNAMED, 30)
        assertEquals(listOf(" 30"), list())
        assertTrue(log.single(), log.single().startsWith("An app that Android doesn't name has an alarm at "))
        assertEquals(1, others.alarms.value.of(setOf(OtherAlarm.UNNAMED)).size)
    }
}
