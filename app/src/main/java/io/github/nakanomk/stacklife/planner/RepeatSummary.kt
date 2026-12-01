package io.github.nakanomk.stacklife.planner

import io.github.nakanomk.stacklife.i18n.AppLanguage
import io.github.nakanomk.stacklife.i18n.uiText
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle

internal fun weekdayLabel(day: Int) = DayOfWeek.of(day).getDisplayName(TextStyle.SHORT,AppLanguage.locale)
internal fun RepeatRule?.summary(): String {
    if (this == null) return uiText("Does not repeat", "不重复")
    val count = every
    val base = when (unit) {
        RepeatUnit.DAILY -> if (count == 1) uiText("Daily","每日") else uiText("Every $count days","每 $count 天")
        RepeatUnit.WEEKLY -> if (count == 1) uiText("Weekly","每周") else uiText("Every $count weeks","每 $count 周")
        RepeatUnit.MONTHLY -> if (count == 1) uiText("Monthly","每月") else uiText("Every $count months","每 $count 个月")
        RepeatUnit.YEARLY -> if (count == 1) uiText("Yearly","每年") else uiText("Every $count years","每 $count 年")
    }
    return buildString {
        append(base)
        monthOrdinal?.let { append(if (it == -1) uiText(" · last"," · 最后一个") else uiText(" · #$it"," · 第 $it 个")) }
        if (weekdayMask != 0) append((1..7).filter { weekdayMask and (1 shl (it-1)) != 0 }.joinToString("/", prefix=" · ", transform=::weekdayLabel))
        else if (monthOrdinal != null || unit == RepeatUnit.WEEKLY) append(uiText(" · start weekday"," · 首日星期"))
        when (val e = end) {
            RepeatEnd.Never -> Unit
            is RepeatEnd.Count -> append(uiText(" · ${e.total} times"," · 共 ${e.total} 次"))
            is RepeatEnd.Until -> append(uiText(" · through "," · 截至 ")).append(LocalDate.ofEpochDay(e.inclusiveDay))
        }
    }
}
