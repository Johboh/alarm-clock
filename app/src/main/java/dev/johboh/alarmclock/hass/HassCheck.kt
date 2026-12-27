package dev.johboh.alarmclock.hass

import dev.johboh.alarmclock.alarm.Alarm

/** What came of a test of the connection. [missing] are sensors that Home Assistant doesn't have, and that needn't be there. */
data class HassCheck(val result: HassResult, val missing: List<String> = emptyList())

/**
 * Tries [config], which needn't be saved. It only looks for the sensors, those of the [alarms] too, if they are there
 * and have both date and time, and changes none. It tells what is wrong with each of them.
 */
suspend fun HassClient.test(config: HassConfig, alarms: List<Alarm>): HassCheck {
    val next = (listOf(config.entityId) + config.nextEntities(alarms)).distinct()
    val optional = listOf(config.skipEntityId, config.skippedEntityId).filter { it.isNotEmpty() }
    val wrong = mutableListOf<String>()
    val missing = mutableListOf<String>()
    for (entity in next + (optional - next)) {
        when (val result = (if (entity in next) read(config, entity) else readOptional(config, entity)).result) {
            // The others would only say the same.
            is HassResult.Failed -> if (result.sensor) wrong += result.message else return HassCheck(result)
            HassResult.Missing -> missing += entity
            HassResult.Ok -> Unit
        }
    }
    optional.filter { it in next }.mapTo(wrong) { "$it is already used for the next alarm. Choose another sensor" }
    return HassCheck(if (wrong.isEmpty()) HassResult.Ok else HassResult.Failed(wrong.joinToString(". "), retry = false, sensor = true), missing)
}
