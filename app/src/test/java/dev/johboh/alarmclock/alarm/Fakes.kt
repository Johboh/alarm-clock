package dev.johboh.alarmclock.alarm

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** The database, in memory. */
class FakeStore : AlarmStore {
    val rows = MutableStateFlow(emptyMap<Long, Alarm>())
    override fun observeAll(): Flow<List<Alarm>> = rows.map { it.values.toList() }
    override suspend fun all() = rows.value.values.sortedBy { it.position }
    override suspend fun get(id: Long) = rows.value[id]
    override suspend fun insert(alarm: Alarm): Long {
        val id = (rows.value.keys.maxOrNull() ?: 0) + 1
        rows.value += id to alarm.copy(id = id)
        return id
    }
    override suspend fun update(alarm: Alarm) {
        if (alarm.id in rows.value) rows.value += alarm.id to alarm
    }
    override suspend fun delete(id: Long) {
        rows.value -= id
    }
}

/** What Android was told: when each alarm fires. */
class FakeScheduler(val times: MutableMap<Long, Long> = mutableMapOf()) : AlarmScheduler {
    override fun set(id: Long, at: Long) {
        times[id] = at
    }
    override fun cancel(id: Long) {
        times -= id
    }
}

/** Does nothing about the alarms. */
open class NoEvents : AlarmEvents {
    override fun ring(alarm: Alarm) = Unit
    override fun missed(alarm: Alarm, at: Long) = Unit
    override fun skipped(alarm: Alarm, at: Long) = Unit
    override fun unskipped(alarm: Alarm, at: Long) = Unit
    override suspend fun changed(byUser: Boolean) = Unit
}
