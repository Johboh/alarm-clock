package dev.johboh.alarmclock.hass

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HassSentTest {
    private val unreachable = HassResult.Failed("Could not reach Home Assistant", retry = true)
    private val refused = HassResult.Failed("Home Assistant does not accept the access token", retry = false)

    @Test
    fun `nothing waits after everything was sent`() {
        for (sent in listOf(HassSent(HassResult.Ok, HassResult.Ok), HassSent(HassResult.Ok, HassResult.Missing))) {
            assertFalse(sent.waiting)
            assertFalse(sent.unchecked)
        }
    }

    @Test
    fun `a time or a skip that couldn't be sent waits`() {
        assertTrue(HassSent(unreachable, HassResult.Ok).waiting)
        assertTrue(HassSent(HassResult.Ok, unreachable).waiting)
        assertTrue(HassSent(refused, unreachable).waiting)
    }

    @Test
    fun `what the user has to put right doesn't wait for another network`() {
        assertFalse(HassSent(refused, refused).waiting)
    }

    @Test
    fun `a time that couldn't be checked doesn't wait`() {
        val sent = HassSent(unreachable.copy(pending = false), HassResult.Ok)
        assertFalse(sent.waiting)
        assertTrue(sent.unchecked)
    }
}
