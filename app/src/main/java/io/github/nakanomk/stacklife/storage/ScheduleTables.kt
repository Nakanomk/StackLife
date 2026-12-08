package io.github.nakanomk.stacklife.storage

import androidx.room.ColumnInfo
import androidx.room.Ignore
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import io.github.nakanomk.stacklife.planner.*

@Entity(tableName = "agenda_schedules", foreignKeys = [ForeignKey(entity = TaskRow::class, parentColumns = ["id"],
    childColumns = ["taskId"], onDelete = ForeignKey.CASCADE)], indices = [Index(value = ["taskId"], unique = true),
    Index(value = ["role"], unique = true), Index(value = ["startMillis","endMillis"]), Index(value = ["endMillis"])])
internal data class ScheduleRow(@PrimaryKey val id: String, val taskId: String?, val startMillis: Long?, val endMillis: Long?,
    val enabled: Boolean, val role: RoutineKind?, val version: Long)

@Entity(tableName = "agenda_schedule_segments", primaryKeys = ["scheduleId", "fromDay"],
    foreignKeys = [ForeignKey(entity = ScheduleRow::class, parentColumns = ["id"], childColumns = ["scheduleId"], onDelete = ForeignKey.CASCADE)])
internal data class SegmentRow(val scheduleId: String, @Embedded val fields: SegmentFields) {
    @Ignore constructor(id: String, segment: SeriesSegment) : this(id, SegmentFields(segment))
    @get:Ignore val segment get() = fields.domain()
}
internal data class SegmentFields(val fromDay: Long, val minute: Int, val zone: String?, val minutes: Int, val endDay: Long?,
    val anchorDay: Long?, @ColumnInfo(defaultValue = "'DAILY'") val frequency: RepeatUnit,
    @ColumnInfo(defaultValue = "1") val repeatEvery: Int, @ColumnInfo(defaultValue = "0") val weekdayMask: Int,
    val monthOrdinal: Int?, val untilDay: Long?, val repeatCount: Int?, @ColumnInfo(defaultValue = "0") val dateShiftDays: Int) {
    @Ignore constructor(s: SeriesSegment) : this(s.fromDay,s.minute,s.zone,s.minutes,s.endDay,s.anchorDay,s.rule.unit,s.rule.every,
        s.rule.weekdayMask,s.rule.monthOrdinal,(s.rule.end as? RepeatEnd.Until)?.inclusiveDay,(s.rule.end as? RepeatEnd.Count)?.total,s.dateShiftDays)
    fun domain(): SeriesSegment {
        require(untilDay == null || repeatCount == null)
        val end = untilDay?.let { RepeatEnd.Until(it) } ?: repeatCount?.let { RepeatEnd.Count(it) } ?: RepeatEnd.Never
        return SeriesSegment(fromDay,minute,zone,minutes,endDay,anchorDay ?: fromDay,RepeatRule(frequency,repeatEvery,weekdayMask,monthOrdinal,end),dateShiftDays)
    }
}

/** An exception has exactly one meaning: moved interval, prior interval held in the tray, or cancelled. */
@Entity(tableName = "agenda_exceptions", primaryKeys = ["scheduleId", "originalDay"],
    foreignKeys = [ForeignKey(entity = ScheduleRow::class, parentColumns = ["id"], childColumns = ["scheduleId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["startMillis","endMillis"]), Index(value = ["endMillis"])])
internal data class ExceptionRow(val scheduleId: String, val originalDay: Long, val startMillis: Long?, val endMillis: Long?, val version: Long,
    val pendingStartMillis: Long? = null, val pendingEndMillis: Long? = null) {
    init {
        require((startMillis == null) == (endMillis == null) && (pendingStartMillis == null) == (pendingEndMillis == null))
        require(startMillis == null || pendingStartMillis == null)
    }
    fun previous() = pendingStartMillis?.let { ExactInterval(it, requireNotNull(pendingEndMillis)) }
}

/** Explicit canonical key. Historical completion need not have an active schedule or course row. */
@Entity(tableName = "agenda_completions")
internal data class CompletionRow(@PrimaryKey val occurrenceKey: String)

@Entity(tableName = "reminder_settings",foreignKeys = [ForeignKey(entity = ScheduleRow::class,parentColumns = ["id"],
    childColumns = ["rootId"],onDelete = ForeignKey.CASCADE)],indices = [Index("rootId")])
internal data class ReminderSettingRow(@PrimaryKey val subject: String, val inherit: Boolean, val rootId: String?)

@Entity(tableName = "reminder_rules", primaryKeys = ["subject", "id"], foreignKeys = [ForeignKey(entity = ReminderSettingRow::class,
    parentColumns = ["subject"], childColumns = ["subject"], onDelete = ForeignKey.CASCADE)], indices = [Index(value = ["instantMillis"])])
internal data class ReminderRuleRow(val subject: String, val id: String, val leadMillis: Long?, val instantMillis: Long?) {
    fun rule() = ReminderRule(id, if (instantMillis != null) ReminderWhen.AtInstant(instantMillis) else ReminderWhen.BeforeStart(requireNotNull(leadMillis)))
}

enum class DeliveryStatus { DELIVERED, DISMISSED }
@Entity(tableName = "reminder_receipts", primaryKeys = ["occurrenceKey", "ruleId", "triggerMillis"], indices = [Index(value = ["triggerMillis"])])
internal data class ReminderReceiptRow(val occurrenceKey: String, val ruleId: String, val triggerMillis: Long, val status: DeliveryStatus)
