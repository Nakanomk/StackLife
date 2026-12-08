package io.github.nakanomk.stacklife.planner

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable enum class EffortLevel(val weight: Int) { LIGHT(1), NORMAL(2), HEAVY(3) }
@Serializable sealed interface EnergySubject {
    @Serializable @SerialName("task") data class Task(val taskId: String) : EnergySubject
    @Serializable @SerialName("occurrence") data class Occurrence(val key: OccurrenceKey) : EnergySubject
}
internal fun EnergySubject.storageKey(): String = Json.encodeToString(this)
fun OccurrenceKey.energySubject(): EnergySubject = if (this is OccurrenceKey.Schedule && originalDay == null)
    EnergySubject.Task(scheduleId) else EnergySubject.Occurrence(this)

@Serializable data class EnergySettings(val enabled: Boolean = false, val manualCapacityUnits: Double? = null,
    val showOverload: Boolean = true) {
    init { require(manualCapacityUnits == null || manualCapacityUnits.isFinite() && manualCapacityUnits > 0) }
}
@Serializable data class DailyEnergyReview(val rating: Int, val excludeFromLearning: Boolean = false) {
    init { require(rating in 1..5) }
}
@Serializable data class EnergyFeedback(val recordedDay: Long, val zoneId: String, val actualMinutes: Int? = null,
    val feltEffort: EffortLevel? = null, val excludeFromLearning: Boolean = false)

data class EnergyCapacity(val samples: Int, val median: Double? = null, val lower: Double? = null, val upper: Double? = null)
data class EnergyItem(val subject: EnergySubject, val title: String?, val minutes: Double?, val level: EffortLevel?,
    val feedback: EnergyFeedback? = null)
data class EnergyDayView(val revision: Long, val day: Long, val settings: EnergySettings, val plannedLoad: Double,
    val recordedLoad: Double, val unrated: Int, val coverage: Double?, val review: DailyEnergyReview?, val capacity: EnergyCapacity,
    val planned: List<EnergyItem>, val recorded: List<EnergyItem>) : QueryResult
data class EnergyHistoryView(val revision: Long, val days: List<EnergyDayView>) : QueryResult
data class EventEnergyView(val revision: Long, val settings: EnergySettings, val manual: EffortLevel?, val inherited: EffortLevel?,
    val suggested: EffortLevel?, val suggestionSamples: Int, val activeObservation: EnergyFeedback?) : QueryResult

@Serializable @SerialName("energy") data class EnergyChangeSnapshot(val settings: EnergySettings? = null,
    val subject: EnergySubject? = null, val level: EffortLevel? = null, val day: Long? = null,
    val review: DailyEnergyReview? = null, val feedback: EnergyFeedback? = null,
    val observationCount: Int? = null, val reviewCount: Int? = null) : ChangeSnapshot
data class EnergyPreferencesView(val revision: Long, val settings: EnergySettings) : QueryResult
