package io.github.nakanomk.stacklife.assistant

import io.github.nakanomk.stacklife.i18n.uiText
import io.github.nakanomk.stacklife.planner.*
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.TreeMap
import java.util.UUID

private val planningZones = ZoneId.getAvailableZoneIds()

internal data class PlanningWindow(val from: LocalDate, val through: LocalDate, val zone: ZoneId) {
    init {
        require(through.toEpochDay() - from.toEpochDay() in 0L..6L) { uiText("Choose one to seven calendar days.", "请选择一至七个日历日。") }
        require(zone.id in planningZones) { uiText("Choose an IANA time zone.", "请选择 IANA 时区。") }
    }
    val start = from.atStartOfDay(zone).toInstant().toEpochMilli()
    val end = through.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

    private fun instant(text: String): Long {
        val at = try { OffsetDateTime.parse(text) } catch (_: java.time.DateTimeException) {
            throw IllegalArgumentException(uiText("Use an ISO date-time with a UTC offset.", "请使用带 UTC 偏移量的 ISO 日期时间。"))
        }
        require(at.nano % 1_000_000 == 0 && at.offset in zone.rules.getValidOffsets(at.toLocalDateTime())) {
            uiText("The offset or precision is invalid for this window's time zone.", "窗口时间精度或偏移量与所选时区不符。")
        }
        return at.toInstant().toEpochMilli()
    }
    fun interval(first: String, last: String): ExactInterval {
        val a = instant(first); val b = instant(last)
        require(a >= start && b <= end && a < b) { uiText("Use a nonempty window inside the queried dates.", "请在查询日期内选择非空窗口。") }
        return ExactInterval(a, b)
    }
}

/** Counted span boundaries let a selected one-off release only its own time, even inside another event. */
internal class SchedulePlanner private constructor(private val counts: TreeMap<Long, Int>) {
    constructor() : this(TreeMap())
    fun copy() = SchedulePlanner(TreeMap(counts))

    fun change(interval: ExactInterval, delta: Int) {
        if (interval.point) return
        val a = interval.startMillis; val b = interval.endMillis
        counts.putIfAbsent(a, counts.floorEntry(a)?.value ?: 0)
        counts.putIfAbsent(b, counts.floorEntry(b)?.value ?: 0)
        var last = counts.lowerEntry(a)?.value ?: 0
        val iter = counts.subMap(a, true, b, false).entries.iterator()
        while (iter.hasNext()) {
            val e = iter.next(); val next = e.value + delta
            require(next >= 0) { changedFacts() }
            if (next == last) iter.remove() else e.setValue(next)
            last = next
        }
        if (counts[b] == last) counts.remove(b)
    }

    fun busy(): List<ExactInterval> = buildList {
        var start: Long? = null
        for ((at, count) in counts) {
            if (count > 0 && start == null) start = at
            if (count == 0 && start != null) { add(ExactInterval(start, at)); start = null }
        }
    }

    fun earliest(windows: List<ExactInterval>, duration: Long, notBefore: Long): ExactInterval? {
        require(duration >= 0)
        var earliest: Long? = null
        for (w in windows) {
            var at = maxOf(w.startMillis, notBefore)
            if (at >= w.endMillis || earliest?.let { at >= it } == true) continue
            if (duration == 0L) { earliest = at; continue }
            var blocked = (counts.floorEntry(at)?.value ?: 0) > 0
            for ((edge, count) in counts.subMap(at, false, w.endMillis, false)) {
                if (!blocked && edge - at >= duration) break
                at = edge; blocked = count > 0
            }
            if (!blocked && w.endMillis - at >= duration && (earliest == null || at < earliest)) earliest = at
        }
        return earliest?.let { ExactInterval(it, it + duration) }
    }

    companion object {
        /** Sweep the endpoints once. Do not expand recurring rules or sort the facts for every task. */
        fun from(events: Collection<ExactInterval>): SchedulePlanner {
            val edges = TreeMap<Long, Int>()
            for (e in events) if (!e.point) {
                edges.merge(e.startMillis, 1, Int::plus); edges.merge(e.endMillis, -1, Int::plus)
            }
            var count = 0
            val it = edges.entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                if (e.value == 0) it.remove() else { count += e.value; e.setValue(count) }
            }
            return SchedulePlanner(edges)
        }
    }
}

internal class PlanningFacts private constructor(val window: PlanningWindow, val revision: Long, val tray: List<QueueTask>,
    val pending: List<PendingOccurrence>, private val owners: Map<String, Owner>, private val original: Map<OccurrenceKey, ExactInterval>,
    private val occupied: SchedulePlanner) {
    // Per context, not per turn: a token obtained from a different day/page is insufficient.
    val disclosedPending = mutableMapOf<OccurrenceKey, PendingOccurrence>()
    val id: String = UUID.randomUUID().toString()
    val busy = occupied.busy()
    private val queuedTray = tray.mapTo(HashSet()) { it.id }
    fun owner(id: String): Owner? = if (id in queuedTray) Owner.QUEUE else owners[id]
    fun calendar() = occupied.copy()
    fun releaseOriginal(roots: Set<String>, calendar: SchedulePlanner) {
        for ((key, interval) in original) if (key is OccurrenceKey.Schedule && key.scheduleId in roots) calendar.change(interval, -1)
    }
    fun releaseOccurrence(key: OccurrenceKey, calendar: SchedulePlanner) { original[key]?.let { calendar.change(it, -1) } }
    fun clip(interval: ExactInterval): ExactInterval? {
        val start = maxOf(interval.startMillis, window.start); val end = minOf(interval.endMillis, window.end)
        return if (start < end) ExactInterval(start, end) else null
    }

    companion object {
        suspend fun read(window: PlanningWindow, day: suspend (PlannerQuery.Day) -> DayPlan): PlanningFacts {
            val events = HashMap<OccurrenceKey, ExactInterval>(); val owners = HashMap<String, Owner>()
            var first: DayPlan? = null
            var date = window.from
            while (date <= window.through) {
                val q = PlannerQuery.Day(date, window.zone); val result = day(q)
                require(result.day == q)
                if (first == null) first = result else require(result.revision == first.revision) { changedFacts() }
                for (e in result.occurrences) {
                    if (e.key in events) continue
                    require(events.size < 4096) { uiText("More than 4096 occurrences. Query fewer days.", "发生项超过 4096 个，请缩短查询日期。") }
                    events[e.key] = ExactInterval(maxOf(window.start, e.startMillis), minOf(window.end, e.endMillis))
                    if (e.taskId != null && e.owner != null) owners[e.taskId] = e.owner
                }
                date = date.plusDays(1)
            }
            val snapshot = requireNotNull(first)
            return PlanningFacts(window, snapshot.revision, snapshot.tray, snapshot.pendingOccurrences, owners, events, SchedulePlanner.from(events.values))
        }
    }
}

internal fun changedFacts(): String = uiText("The planner changed. Recheck the plan against current facts.", "日程数据已改变，请重新核对方案。")
