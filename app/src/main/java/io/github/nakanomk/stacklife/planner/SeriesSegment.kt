package io.github.nakanomk.stacklife.planner

import io.github.nakanomk.stacklife.i18n.uiText
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.serialization.Serializable

@Serializable
data class ExactInterval(val startMillis: Long, val endMillis: Long) {
    init { require(endMillis >= startMillis) { uiText("End must not precede start.", "结束不能早于开始。") } }
    val point: Boolean get() = startMillis == endMillis

    fun intersects(from: Long, until: Long): Boolean = intersectsWindow(startMillis, endMillis, from, until)
}

internal fun intersectsWindow(start: Long, end: Long, from: Long, until: Long): Boolean =
    from < until && start < until && (end > from || start == end && start == from)

/** Bound civil rule; the key day precedes any date shift or exception. */
@Serializable
data class SeriesSegment(val fromDay: Long, val minute: Int, val zone: String?, val minutes: Int, val endDay: Long? = null,
    val anchorDay: Long = fromDay, val rule: RepeatRule = RepeatRule(RepeatUnit.DAILY), val dateShiftDays: Int = 0) {
    @kotlinx.serialization.Transient private var cursor: NominalDates? = null
    private val dates get() = cursor ?: NominalDates(LocalDate.ofEpochDay(anchorDay),rule).also { cursor = it }
    init {
        require(anchorDay in civilDays && rule.matchesAnchor(LocalDate.ofEpochDay(anchorDay))) {
            uiText("The start date must match the selected weekdays, monthly position and end date.", "首日须符合所选星期、月序位及截止日期。")
        }
        require(minute in 0..1439 && minutes >= 0) { uiText("Invalid series time or duration.", "系列时刻或时长无效。") }
        require(endDay == null || endDay >= fromDay) { uiText("The last date precedes the first.", "截止日期不能早于首日。") }
        require(fromDay in civilDays && (endDay == null || endDay in civilDays)) {
            uiText("Choose a civil date in years 1–9999.", "请选择公元 1–9999 年内的日期。")
        }
        require(zone == null || zone in regionIds) { uiText("Choose an IANA time zone.", "请选择 IANA 时区。") }
    }

    fun intervalOn(day: Long, deviceZone: ZoneId): ExactInterval? {
        if (day !in civilDays || day < fromDay || endDay != null && day > endDay) return null
        val shifted = day + dateShiftDays
        if (shifted !in civilDays) return null
        var match = false
        dates.visit(day,day,false) { match = true; false }
        return if (match) interval(LocalDate.ofEpochDay(shifted), zone?.let(ZoneId::of) ?: deviceZone) else null
    }

    private fun interval(date: LocalDate, zoneId: ZoneId): ExactInterval? {
        // atZone shifts a clock gap forward and picks the earlier offset of a fold. A
        // skipped civil date has no occurrence: never silently move it to the following day.
        val start = date.atTime(LocalTime.ofSecondOfDay(minute * 60L)).atZone(zoneId)
        if (start.toLocalDate() != date) return null
        val millis = start.toInstant().toEpochMilli()
        return ExactInterval(millis, Math.addExact(millis, minutes * 60_000L))
    }

    /** Sorted actual-start cursor with offset-bound lookahead, also used by reminders and Upcoming. */
    internal fun starts(lower: Long, upper: Long, deviceZone: ZoneId, nextSegmentDay: Long?, reverse: Boolean = false,
        emit: (Long, ExactInterval) -> Boolean) {
        if (lower > upper) return
        val first = maxOf(fromDay, Instant.ofEpochMilli(lower).atOffset(ZoneOffset.MIN).toLocalDate().toEpochDay() - dateShiftDays)
        val last = minOf(endDay ?: civilDays.last, nextSegmentDay?.minus(1) ?: civilDays.last,
            Instant.ofEpochMilli(upper).atOffset(ZoneOffset.MAX).toLocalDate().toEpochDay() - dateShiftDays)
        if (first > last) return
        val z = zone?.let(ZoneId::of) ?: deviceZone
        val pending = java.util.PriorityQueue(if (reverse) actualOrder.reversed() else actualOrder)
        fun drain(bound: Long, all: Boolean): Boolean {
            while (pending.isNotEmpty()) {
                val head = pending.peek()!!
                if (!all && if (reverse) head.interval.startMillis <= bound else head.interval.startMillis >= bound) break
                pending.remove(); if (!emit(head.day,head.interval)) return false
            }
            return true
        }
        var active = true
        dates.visit(first,last,reverse) { day ->
            val shifted = day + dateShiftDays
            val wall = shifted * 86_400_000L + minute * 60_000L
            active = drain(wall + if (reverse) 64_800_000L else -64_800_000L, false)
            if (active && shifted in civilDays) interval(LocalDate.ofEpochDay(shifted),z)?.let {
                if (it.startMillis in lower..upper) pending.add(DatedInterval(day,it))
            }
            active
        }
        if (active) drain(0,true)
    }

    internal fun between(from: Long, until: Long, deviceZone: ZoneId, nextSegmentDay: Long?, emit: (Long, ExactInterval) -> Unit) {
        if (from >= until) return
        val span = minutes * 60_000L
        starts(if (from < Long.MIN_VALUE + span) Long.MIN_VALUE else from-span, until-1, deviceZone,nextSegmentDay) { day,i ->
            if (i.intersects(from,until)) emit(day,i)
            true
        }
    }
}
private data class DatedInterval(val day: Long, val interval: ExactInterval)
private val actualOrder = compareBy<DatedInterval> { it.interval.startMillis }.thenBy { it.day }
private val regionIds = ZoneId.getAvailableZoneIds()
internal fun SeriesSegment.validFor(role: RoutineKind?) = if (role == null) zone != null else
    rule.unit == RepeatUnit.DAILY && rule.every == 1 && rule.end !is RepeatEnd.Count
