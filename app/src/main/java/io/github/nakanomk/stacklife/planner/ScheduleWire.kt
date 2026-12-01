package io.github.nakanomk.stacklife.planner

import kotlinx.serialization.json.*

internal val historyJson = Json { encodeDefaults = true }

/** Version-one snapshots contained daily-only segments and omitted true appearance defaults. */
internal fun upgradeV1Snapshot(value: JsonElement): JsonElement = when (value) {
    is JsonArray -> JsonArray(value.map(::upgradeV1Snapshot))
    is JsonObject -> {
        require("scheduleDefaults" !in value)
        if (value["type"] == JsonPrimitive("series")) require("segments" !in value && "first" !in value && "requestedStartMillis" !in value && "requestedDurationMillis" !in value)
        val fields = value.mapValues { upgradeV1Snapshot(it.value) }.toMutableMap()
        when (value["type"]) {
            JsonPrimitive("daily") -> {
                val segments = value.getValue("segments").jsonArray
                require(segments.isNotEmpty() && segments.all { it.jsonObject.keys.all(legacySegmentFields::contains) })
                fields["type"] = JsonPrimitive("series")
            }
            JsonPrimitive("appearance") -> {
                val appearance = value.getValue("value").jsonObject
                val migrated = PortableAppearance.currentFields(appearance)
                if ("showNowLine" !in migrated) fields["value"] = JsonObject(migrated + ("showNowLine" to JsonPrimitive(true)))
            }
            else -> Unit
        }
        JsonObject(fields)
    }
    else -> value
}
internal val legacySegmentFields = setOf("fromDay", "minute", "zone", "minutes", "endDay")
internal fun savedSchedulePayload(element: JsonObject): JsonElement = when (element["payloadVersion"]?.jsonPrimitive?.int ?: 1) {
    1 -> JsonObject(upgradeV1Snapshot(element).jsonObject + ("payloadVersion" to JsonPrimitive(2)))
    2 -> element
    else -> throw IllegalArgumentException("Unsupported saved schedule version")
}
internal fun decodeSavedSchedule(text: String): SavedSchedule = historyJson.decodeFromJsonElement(
    savedSchedulePayload(historyJson.parseToJsonElement(text).jsonObject))
