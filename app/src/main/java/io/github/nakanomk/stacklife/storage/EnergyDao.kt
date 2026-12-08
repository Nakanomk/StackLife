package io.github.nakanomk.stacklife.storage

import androidx.room.*
import io.github.nakanomk.stacklife.energy.EnergySample
import io.github.nakanomk.stacklife.planner.*

@Entity(tableName = "energy_settings")
internal data class EnergySettingsRow(@PrimaryKey val id: Int = 1, val enabled: Boolean = false,
    val manualCapacityUnits: Double? = null, val showOverload: Boolean = true) {
    fun view() = EnergySettings(enabled,manualCapacityUnits,showOverload)
}
@Entity(tableName = "energy_effort", indices = [Index("rootId")])
internal data class EnergyEffortRow(@PrimaryKey val subject: String, val level: EffortLevel, val updatedRevision: Long,
    val labelKey: String, val rootId: String?)
@Entity(tableName = "energy_observations", indices = [Index("recordedDay"), Index("seriesKey"), Index("familyKey")])
internal data class EnergyObservationRow(@PrimaryKey val subject: String, val completedAtMillis: Long, val cancelledAtMillis: Long?,
    val recordedDay: Long, val zoneId: String, val plannedMillis: Long?, val plannedEffort: EffortLevel?, val actualMinutes: Int?,
    val feltEffort: EffortLevel?, val excludeFromLearning: Boolean, val seriesKey: String?, val familyKey: String,
    val effortLabelKey: String?, val revision: Long) {
    fun feedback() = EnergyFeedback(recordedDay,zoneId,actualMinutes,feltEffort,excludeFromLearning)
    fun sample() = EnergySample(subject,recordedDay,completedAtMillis,plannedMillis,plannedEffort,actualMinutes,feltEffort,
        excludeFromLearning,seriesKey,familyKey,effortLabelKey)
}
@Entity(tableName = "energy_days")
internal data class EnergyDayRow(@PrimaryKey val day: Long, val zoneId: String, val rating: Int, val excludeFromLearning: Boolean,
    val updatedAtMillis: Long) {
    fun review() = DailyEnergyReview(rating,excludeFromLearning)
}
@Dao internal interface EnergyDao {
    @Query("SELECT * FROM energy_settings WHERE id=1") fun settings(): EnergySettingsRow?
    @Query("SELECT * FROM energy_effort WHERE subject=:key") fun effort(key: String): EnergyEffortRow?
    @Query("SELECT * FROM energy_effort WHERE subject IN (:keys)") fun efforts(keys: List<String>): List<EnergyEffortRow>
    @Query("SELECT * FROM energy_effort WHERE rootId IN (:ids)") fun rootEfforts(ids: List<String>): List<EnergyEffortRow>
    @Query("SELECT * FROM energy_effort ORDER BY subject") fun efforts(): List<EnergyEffortRow>
    @Query("SELECT * FROM energy_observations WHERE subject=:key") fun observation(key: String): EnergyObservationRow?
    @Query("SELECT * FROM energy_observations WHERE cancelledAtMillis IS NULL AND recordedDay BETWEEN :from AND :through ORDER BY recordedDay,completedAtMillis,subject")
    fun active(from: Long, through: Long): List<EnergyObservationRow>
    @Query("SELECT * FROM energy_observations WHERE cancelledAtMillis IS NULL AND recordedDay BETWEEN :from AND :through AND (seriesKey=:series OR familyKey=:family)")
    fun related(from: Long, through: Long, series: String?, family: String): List<EnergyObservationRow>
    @Query("SELECT * FROM energy_observations ORDER BY subject LIMIT :limit OFFSET :offset") fun observations(limit: Int, offset: Int): List<EnergyObservationRow>
    @Query("SELECT COUNT(*) FROM energy_observations") fun observationCount(): Int
    @Query("SELECT * FROM energy_days WHERE day=:day") fun day(day: Long): EnergyDayRow?
    @Query("SELECT * FROM energy_days WHERE day BETWEEN :from AND :through ORDER BY day") fun days(from: Long, through: Long): List<EnergyDayRow>
    @Query("SELECT COUNT(*) FROM energy_days") fun dayCount(): Int
    @Upsert fun put(row: EnergySettingsRow)
    @Upsert fun put(row: EnergyDayRow)
    @Upsert fun put(row: EnergyEffortRow)
    @Upsert fun put(row: EnergyObservationRow)
    @Query("DELETE FROM energy_days WHERE day=:day") fun removeDay(day: Long)
    @Query("DELETE FROM energy_effort WHERE subject=:key") fun removeEffort(key: String)
    @Query("DELETE FROM energy_observations WHERE subject=:key") fun removeObservation(key: String)
    @Query("DELETE FROM energy_observations") fun clearObservations()
    @Query("DELETE FROM energy_days") fun clearDays()
}
