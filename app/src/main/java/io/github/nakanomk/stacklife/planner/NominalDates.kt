package io.github.nakanomk.stacklife.planner

import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters
import org.dmfs.rfc5545.DateTime
import org.dmfs.rfc5545.recur.RecurrenceRule

private val isoDays = arrayOf("MO", "TU", "WE", "TH", "FR", "SA", "SU")
private fun LocalDate.allDay() = DateTime(year,monthValue - 1,dayOfMonth)
private fun DateTime.date() = LocalDate.of(year,month + 1,dayOfMonth)

/** A segment-local date cursor. Calendar arithmetic seeks a cycle; lib-recur emits its dates.
 * COUNT always starts at the real DTSTART, independently of cutovers, skipped dates and exceptions. */
internal class NominalDates(private val anchor: LocalDate, private val spec: RepeatRule) {
    private val mask = spec.weekdayMask.takeUnless { it == 0 } ?: (1 shl (anchor.dayOfWeek.value - 1))
    private val weekStart = anchor.minusDays(anchor.dayOfWeek.value - 1L)
    private val month = YearMonth.from(anchor)
    private val rule = RecurrenceRule(buildString {
        append("FREQ=").append(spec.unit.name).append(";INTERVAL=").append(spec.every).append(";WKST=MO")
        if (spec.unit == RepeatUnit.WEEKLY) append(";BYDAY=").append(isoDays.indices.filter { mask and (1 shl it) != 0 }.joinToString(",") { isoDays[it] })
        if (spec.monthOrdinal != null) append(";BYDAY=").append(spec.monthOrdinal).append(isoDays[mask.countTrailingZeroBits()])
    }, RecurrenceRule.RfcMode.RFC5545_STRICT)
    private val counted: LongArray? = (spec.end as? RepeatEnd.Count)?.let { end ->
        val days = LongArray(end.total); var n = 0; val iterator = rule.iterator(anchor.allDay())
        while (n < days.size && iterator.hasNext()) {
            val d = iterator.nextDateTime(); if (d.year > 9999) break
            days[n++] = d.date().toEpochDay()
        }
        if (n == days.size) days else days.copyOf(n)
    }

    fun visit(lower: Long, upper: Long, reverse: Boolean, emit: (Long) -> Boolean) {
        val first = maxOf(lower,anchor.toEpochDay()); val last = minOf(upper,civilDays.last,(spec.end as? RepeatEnd.Until)?.inclusiveDay ?: civilDays.last)
        if (last < first) return
        counted?.let { a ->
            val lo = a.binarySearch(first).let { if (it < 0) -it-1 else it }
            val hi = a.binarySearch(last).let { if (it < 0) -it-2 else it }
            if (reverse) { for (i in hi downTo lo) if (!emit(a[i])) break }
            else for (i in lo..hi) if (!emit(a[i])) break
            return
        }
        fun cycle(day: Long): Long {
            val d = LocalDate.ofEpochDay(day)
            return when (spec.unit) {
                RepeatUnit.DAILY -> day - anchor.toEpochDay()
                RepeatUnit.WEEKLY -> (day - weekStart.toEpochDay()) / 7
                RepeatUnit.MONTHLY -> (d.year-anchor.year)*12L + d.monthValue-anchor.monthValue
                RepeatUnit.YEARLY -> (d.year-anchor.year).toLong()
            } / spec.every
        }
        fun seed(index: Long): LocalDate? {
            val step = index * spec.every
            return when (spec.unit) {
                RepeatUnit.DAILY -> anchor.plusDays(step)
                RepeatUnit.WEEKLY -> weekStart.plusWeeks(step).plusDays(mask.countTrailingZeroBits().toLong()).let { maxOf(it,anchor) }
                RepeatUnit.MONTHLY, RepeatUnit.YEARLY -> {
                    val m = if (spec.unit == RepeatUnit.MONTHLY) month.plusMonths(step) else month.plusYears(step)
                    if (spec.monthOrdinal != null) m.atDay(1).with(TemporalAdjusters.dayOfWeekInMonth(spec.monthOrdinal, anchor.dayOfWeek))
                    else if (anchor.dayOfMonth <= m.lengthOfMonth()) m.atDay(anchor.dayOfMonth) else null
                }
            }
        }
        val begin = cycle(first); val end = cycle(last)
        if (!reverse) {
            for (index in begin..end) {
                val seed = seed(index) ?: continue
                val it = rule.iterator(seed.allDay())
                while (it.hasNext()) {
                    val d = it.nextDateTime(); if (d.year > 9999) return
                    val day = d.date().toEpochDay(); if (day > last || day >= first && !emit(day)) return
                }
                return
            }
        } else {
            val buffer = LongArray(if (spec.unit == RepeatUnit.WEEKLY) 7 else 1)
            for (index in end downTo begin) {
                val seed = seed(index) ?: continue
                val it = rule.iterator(seed.allDay()); var n = 0
                val stop = if (spec.unit == RepeatUnit.WEEKLY) weekStart.plusWeeks(index * spec.every).toEpochDay()+6 else seed.toEpochDay()
                while (n < buffer.size && it.hasNext()) {
                    val d = it.nextDateTime(); if (d.year > 9999) break
                    val day = d.date().toEpochDay(); if (day > minOf(stop,last)) break
                    if (day >= first) buffer[n++] = day
                }
                for (i in n-1 downTo 0) if (!emit(buffer[i])) return
            }
        }
    }
}
internal fun RepeatRule.matchesAnchor(date: LocalDate): Boolean {
    val bit = 1 shl (date.dayOfWeek.value - 1)
    return (weekdayMask == 0 || weekdayMask and bit != 0) &&
        (monthOrdinal == null || date.with(TemporalAdjusters.dayOfWeekInMonth(monthOrdinal,date.dayOfWeek)) == date) &&
        (end !is RepeatEnd.Until || date.toEpochDay() <= end.inclusiveDay)
}
