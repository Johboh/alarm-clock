package dev.johboh.alarmclock.hass

import dev.johboh.alarmclock.alarm.Alarm

/** What came of a test of the connection. [missing] are sensors that Home Assistant doesn't have, and that needn't be there. */
data class HassCheck(val result: HassResult, val missing: List<String> = emptyList())

/** Tries [config], which needn't be saved. It only looks for the sensors, those of the [alarms] too, and changes none. */
suspend fun HassClient.test(config: HassConfig, alarms: List<Alarm>): HassCheck {
    val next = (listOf(config.entityId) + config.nextEntities(alarms)).distinct()
    for (entity in next) read(config, entity).result.let { if (it is HassResult.Failed) return HassCheck(it) }

    val optional = listOf(config.skipEntityId, config.skippedEntityId).filter { it.isNotEmpty() }
    optional.find { it in next }?.let {
        return HassCheck(HassResult.Failed("$it is already used for the next alarm. Choose another sensor", retry = false))
    }
    val results = optional.associateWith { readOptional(config, it).result }
    return HassCheck(results.values.find { it is HassResult.Failed } ?: HassResult.Ok, results.filterValues { it == HassResult.Missing }.keys.toList())
}
