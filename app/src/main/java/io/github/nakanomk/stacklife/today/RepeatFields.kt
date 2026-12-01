package io.github.nakanomk.stacklife.today

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import io.github.nakanomk.stacklife.appearance.DateWheelField
import io.github.nakanomk.stacklife.appearance.NumberWheelField
import io.github.nakanomk.stacklife.i18n.uiText
import io.github.nakanomk.stacklife.planner.*
import io.github.nakanomk.stacklife.workspace.*
import java.time.LocalDate

/** Frequency, interval, selector and end are edited together, independent of any actual slot. */
@Composable internal fun RepeatFields(value: RepeatRule?, enabled: Boolean, allowOnce: Boolean = true, onChange:(RepeatRule?) -> Unit) {
    Choice(uiText("Frequency","重复频率"),(if (allowOnce) listOf(null) else emptyList())+RepeatUnit.entries,value?.unit,
        { it?.let { u -> RepeatRule(u) }.summary() },Modifier.testTag("repeat-frequency"),enabled=enabled) { unit ->
        onChange(unit?.let { RepeatRule(it,every=value?.every ?: 1,end=value?.end ?: RepeatEnd.Never) }) }
    if (value == null) return
    NumberWheelField(uiText("Repeat interval","重复间隔"),value.every,1..99,enabled,Modifier.testTag("repeat-every")) { onChange(value.copy(every=it)) }
    if (value.unit == RepeatUnit.WEEKLY) {
        CheckRow(uiText("Weekday of first placement","首次安排当日"),value.weekdayMask == 0,enabled) {
            onChange(value.copy(weekdayMask = if (value.weekdayMask == 0) 1 else 0))
        }
        for (n in 1..7) { val bit = 1 shl (n-1)
            CheckRow(weekdayLabel(n),value.weekdayMask and bit != 0,enabled) { onChange(value.copy(weekdayMask=value.weekdayMask xor bit)) }
        }
    }
    if (value.unit == RepeatUnit.MONTHLY) {
        Choice(uiText("Day of month","月内日期"),listOf(null,1,2,3,4,-1),value.monthOrdinal,{ n -> when(n) {
            null -> uiText("Date of first placement","首次安排的日号"); -1 -> uiText("Last weekday","最后一个指定星期"); else -> uiText("Weekday #$n","第 $n 个指定星期")
        } },enabled=enabled) { onChange(value.copy(monthOrdinal=it,weekdayMask=if (it == null) 0 else value.weekdayMask)) }
        if (value.monthOrdinal != null) Choice(uiText("Weekday","星期"),(0..7).toList(),if (value.weekdayMask == 0) 0 else value.weekdayMask.countTrailingZeroBits()+1,
            { if (it == 0) uiText("Weekday of first placement","首次安排当日") else weekdayLabel(it) },enabled=enabled) {
            onChange(value.copy(weekdayMask=if (it == 0) 0 else 1 shl (it-1))) }
    }
    val end = value.end
    Choice(uiText("Ends","结束条件"),listOf(0,1,2),when(end) { RepeatEnd.Never -> 0; is RepeatEnd.Until -> 1; is RepeatEnd.Count -> 2 },
        { when(it) { 0 -> uiText("Never","永不结束"); 1 -> uiText("Through date (inclusive)","截至某日（含）"); else -> uiText("After a number of occurrences","共几次") } },enabled=enabled) {
        onChange(value.copy(end=when(it) { 0 -> RepeatEnd.Never; 1 -> RepeatEnd.Until(LocalDate.now().toEpochDay()); else -> RepeatEnd.Count(1) })) }
    if (end is RepeatEnd.Until) { val date=LocalDate.ofEpochDay(end.inclusiveDay)
        DateWheelField(uiText("Through date","截止日期"),date,date,enabled,Modifier) { onChange(value.copy(end=RepeatEnd.Until(it.toEpochDay()))) } }
    if (end is RepeatEnd.Count) NumberWheelField(uiText("Occurrences","重复次数"),end.total,1..730,enabled,Modifier.testTag("repeat-count")) {
        onChange(value.copy(end=RepeatEnd.Count(it))) }
}
