package io.github.nakanomk.stacklife.planner

import io.github.nakanomk.stacklife.i18n.uiText
import java.time.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable enum class RepeatUnit { DAILY, WEEKLY, MONTHLY, YEARLY }
@Serializable sealed interface RepeatEnd {
    @Serializable @SerialName("never") data object Never : RepeatEnd
    @Serializable @SerialName("until") data class Until(val inclusiveDay: Long) : RepeatEnd {
        init { require(inclusiveDay in civilDays) }
    }
    @Serializable @SerialName("count") data class Count(val total: Int) : RepeatEnd {
        init { require(total in 1..730) { uiText("Choose 1–730 occurrences.", "重复次数须为 1–730。") } }
    }
}
@Serializable data class RepeatRule(val unit: RepeatUnit, val every: Int = 1, val weekdayMask: Int = 0,
    val monthOrdinal: Int? = null, val end: RepeatEnd = RepeatEnd.Never) {
    init {
        require(every in 1..99 && weekdayMask in 0..127 && (weekdayMask == 0 || unit == RepeatUnit.WEEKLY ||
            unit == RepeatUnit.MONTHLY && monthOrdinal != null && weekdayMask.countOneBits() == 1))
        require(monthOrdinal == null || unit == RepeatUnit.MONTHLY && (monthOrdinal in 1..4 || monthOrdinal == -1))
    }
}
internal val civilDays = LocalDate.of(1,1,1).toEpochDay()..LocalDate.of(9999,12,31).toEpochDay()
@Serializable data class TaskScheduleDefaults(val repeat: RepeatRule? = null, val reminders: List<ReminderRule>? = null) {
    init {
        if (reminders != null) {
            val ids = HashSet<String>(); val times = HashSet<Long>()
            require(reminders.all { it.id.isNotBlank() && it.id.length <= 128 && ids.add(it.id) &&
                it.time is ReminderWhen.BeforeStart && times.add(it.time.leadMillis) }) {
                uiText("Task defaults accept distinct relative reminders only.", "任务默认提醒只能使用不同的相对提前量。")
            }
        }
    }
}
internal val neutralDefaults = TaskScheduleDefaults()
internal fun TaskScheduleDefaults.stored() = if (this == neutralDefaults) "{}" else Json.encodeToString(this)
internal fun String.taskDefaults(): TaskScheduleDefaults = if (this == "{}") neutralDefaults else Json.decodeFromString(this)
