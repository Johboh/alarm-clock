package dev.johboh.alarmclock.ui.settings

import dev.johboh.alarmclock.system.RingSettings
import org.junit.Assert.assertEquals
import org.junit.Test

class RingTextTest {
    @Test fun `one line says how alarms ring`() {
        val all = RingSettings(snoozeMinutes = 10, fadeIn = true, vibrate = true)
        assertEquals("Snoozes for 10 minutes, starts quietly and vibrates", ringText(all))
        assertEquals("Snoozes for 10 minutes and vibrates", ringText(all.copy(fadeIn = false)))
        assertEquals("Snoozes for 1 minute", ringText(all.copy(snoozeMinutes = 1, fadeIn = false, vibrate = false)))
    }
}
