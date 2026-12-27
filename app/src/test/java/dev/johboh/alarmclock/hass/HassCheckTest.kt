package dev.johboh.alarmclock.hass

import dev.johboh.alarmclock.alarm.Alarm
import kotlinx.coroutines.runBlocking
import mockwebserver3.junit4.MockWebServerRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** The test of a connection, before it is saved. */
class HassCheckTest {
    @get:Rule val serverRule = MockWebServerRule()
    private val server get() = serverRule.server

    private val home = FakeHome(HassConfig.DEFAULT_ENTITY, HassConfig.DEFAULT_SKIP_ENTITY, HassConfig.DEFAULT_SKIPPED_ENTITY)
    private lateinit var config: HassConfig
    private var alarms = emptyList<Alarm>()

    @Before fun start() {
        server.dispatcher = home
        config = HassConfig(server.url("/").toString(), "secret")
    }

    private fun test(config: HassConfig = this.config) = runBlocking { HassClient().test(config, alarms) }

    @Test fun `it finds the sensors, and changes none`() {
        alarms = listOf(Alarm(hour = 7, minute = 0, publish = true, nextAt = 1_800_000_000_000))
        assertEquals(HassCheck(HassResult.Ok), test())
        assertTrue(home.bodies.isEmpty())
        assertEquals(3, server.requestCount)
    }

    @Test fun `only the sensors for skipping can be missing`() {
        home.times -= HassConfig.DEFAULT_SKIPPED_ENTITY
        assertEquals(HassCheck(HassResult.Ok, listOf(HassConfig.DEFAULT_SKIPPED_ENTITY)), test())
        home.times -= HassConfig.DEFAULT_ENTITY
        assertTrue((test().result as HassResult.Failed).message.contains(HassConfig.DEFAULT_ENTITY))
    }

    @Test fun `sensors that aren't wanted aren't looked for`() {
        home.times.keys.retainAll(setOf(HassConfig.DEFAULT_ENTITY))
        assertEquals(HassCheck(HassResult.Ok), test(config.copy(skipEntityId = "", skippedEntityId = "")))
        assertEquals(1, server.requestCount)
    }

    @Test fun `the sensor of an alarm has to be there too, and can't be one for skipping`() {
        alarms = listOf(Alarm(hour = 7, minute = 0, publish = true, entityId = "input_datetime.gym"))
        assertTrue((test().result as HassResult.Failed).message.contains("input_datetime.gym"))
        alarms = listOf(alarms.single().copy(entityId = HassConfig.DEFAULT_SKIP_ENTITY))
        assertTrue((test().result as HassResult.Failed).message.contains("already used"))
    }

    @Test fun `every sensor of the wrong type is named`() {
        home.dates += listOf(HassConfig.DEFAULT_ENTITY, HassConfig.DEFAULT_SKIP_ENTITY)
        val message = (test().result as HassResult.Failed).message
        for (entity in home.dates) assertTrue(message, "$entity has to be a helper with both date and time" in message)
        assertFalse(message, HassConfig.DEFAULT_SKIPPED_ENTITY in message)
    }

    @Test fun `a wrong token is found, and tried only once`() {
        assertFalse((test(config.copy(token = "wrong")).result as HassResult.Failed).retry)
        assertEquals(1, server.requestCount)
    }

    @Test fun `mistakes are found without a test`() {
        assertNull(HassConfig("ha.lan", "secret").mistake)
        assertEquals("The address is missing", HassConfig("", "secret").mistake)
        assertEquals("The address doesn't look like one", HassConfig("http://", "secret").mistake)
        assertEquals("The access token is missing", HassConfig("ha.lan", " ").mistake)
        assertEquals("One of the sensors isn't right yet", HassConfig("ha.lan", "secret", entityId = "light.bed").mistake)
        // No connection is no mistake: that is how one is removed.
        assertNull(HassConfig(" ", "").mistake)
        assertEquals("One of the sensors isn't right yet", HassConfig(entityId = "").mistake)
    }
}
