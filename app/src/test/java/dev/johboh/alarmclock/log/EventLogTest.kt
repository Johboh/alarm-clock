package dev.johboh.alarmclock.log

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

class EventLogTest {
    private val kept = mutableListOf<LogEvent>()
    private val gate = CompletableDeferred<Unit>()
    private var broken = false
    private val dao = object : LogDao {
        override suspend fun insert(event: LogEvent) {
            gate.await()
            if (broken) throw IOException("The disk is full")
            kept += event
        }
        override fun observe(categories: List<LogCategory>, levels: List<LogLevel>, limit: Int) = emptyFlow<List<LogEvent>>()
        override suspend fun deleteOlderThan(before: Long) = Unit
    }

    @Test fun `nobody waits for the log, and it stays in order`() = runBlocking {
        val scope = CoroutineScope(Job() + Dispatchers.Default)
        val log = EventLog(dao, scope)
        repeat(100) { log.alarms.info("$it") }
        log.hass.warn("last")
        assertTrue(kept.isEmpty())
        gate.complete(Unit)
        log.flush()
        assertEquals(List(100) { "$it" } + "last", kept.map { it.message })
        assertEquals(LogEvent(0, kept.last().time, LogLevel.WARN, LogCategory.HASS, "last"), kept.last())
        scope.cancel()
    }

    @Test fun `a line that can't be kept stops nothing`() = runBlocking {
        val scope = CoroutineScope(Job() + Dispatchers.Default)
        val log = EventLog(dao, scope)
        gate.complete(Unit)
        broken = true
        log.app.error("Lost", IOException("why"))
        log.flush()
        broken = false
        log.app.error("Kept", IOException("why"))
        log.flush()
        assertEquals(listOf("Kept: IOException: why"), kept.map { it.message })
        scope.cancel()
    }

    @Test fun `times and durations`() {
        val at = Instant.parse("2026-12-28T05:45:07Z").toEpochMilli()
        assertEquals("Mon 28 Dec 06:45", logTime(at, ZoneId.of("Europe/Stockholm")))
        assertEquals("Mon 28 Dec 06:45:07", logTimeExact(at, ZoneId.of("Europe/Stockholm")))
        assertEquals(
            listOf("0 ms", "999 ms", "2.5 s", "4 min", "1 h", "3 h 20 min"),
            listOf(0L, 999, 2_500, 4 * 60_000 + 59_000, 60 * 60_000, 200 * 60_000).map(::logDuration),
        )
    }
}
