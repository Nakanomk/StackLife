package io.github.nakanomk.stacklife.storage

import io.github.nakanomk.stacklife.energy.EnergyLearner
import io.github.nakanomk.stacklife.planner.*
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Used only under the query's Room read transaction. Calendar ranges are civil days, not fixed 24-hour bins. */
internal class EnergyReader(private val db: PlannerDatabase) {
    private val dao = db.energyDao()
    private val schedule = ScheduleReader(db.scheduleDao())
    fun settings() = dao.settings()?.view() ?: EnergySettings()
    fun event(raw: EnergySubject, revision: Long, clock: Clock): EventEnergyView {
        val settings = settings(); val s = raw.canonical(); val key = s.storageKey(); val manual = dao.effort(key)?.level
        val parent = s.parentSubject(); val inherited = parent?.let { dao.effort(it.storageKey())?.level }
        val observation = dao.observation(key)?.takeIf { it.cancelledAtMillis == null }?.feedback()
        fun fact(): EnergyFact? = when (s) {
            is EnergySubject.Task -> db.graphDao().linkableTask(s.taskId)?.let { taskFact(it,null,schedule.load(it.id)?.pattern is SchedulePattern.Series) }
            is EnergySubject.Occurrence -> when (val k = s.key) {
                is OccurrenceKey.Course -> db.readOccurrence(k,clock.zone)?.let { courseFact(k.occurrence,it.endMillis-it.startMillis) }
                is OccurrenceKey.Schedule -> parent?.let { db.graphDao().linkableTask(it.taskId) }?.let { taskFact(it,null,true) }
            }
        }
        val suggestion = if (settings.enabled && manual == null && inherited == null) fact()?.let { f ->
            val day = LocalDate.now(clock).toEpochDay()
            EnergyLearner.suggest(day,f.seriesKey,f.familyKey,dao.related(day-56,day-1,f.seriesKey,f.familyKey).map { it.sample() })
        } else null
        return EventEnergyView(revision,settings,manual,inherited,suggestion?.first,suggestion?.second ?: 0,observation)
    }

    fun days(from: LocalDate, through: LocalDate, zone: ZoneId, revision: Long): List<EnergyDayView> {
        val first = from.toEpochDay(); val last = through.toEpochDay(); val settings = settings()
        val history = dao.active(first-56,last); val samples = history.map { it.sample() }
        val reviews = dao.days(first-56,last).associate { it.day to it.review() }
        val start = from.atStartOfDay(zone).toInstant().toEpochMilli(); val end = through.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val events = schedule.between(start,end,zone) + db.courseDao().intersecting(start,end).map { it.agenda(false) }
        val subjects = events.map { it.key.energySubject() }
        val keys = buildSet { for (s in subjects) { add(s.storageKey());s.parentSubject()?.let { add(it.storageKey()) } } }
        val efforts = buildMap { for (batch in keys.chunked(900)) for (r in dao.efforts(batch)) put(r.subject,r.level) }
        val plans = mutableMapOf<Long,MutableList<EnergyItem>>()
        for ((index,event) in events.withIndex()) {
            val s = subjects[index]; val level = efforts[s.storageKey()] ?: s.parentSubject()?.let { efforts[it.storageKey()] }
            if (event.role != null && level == null) continue
            val a = maxOf(event.startMillis,start); val b = minOf(event.endMillis,end)
            var day = Instant.ofEpochMilli(a).atZone(zone).toLocalDate(); var instant = a
            do {
                val next = day.plusDays(1); val boundary = next.atStartOfDay(zone).toInstant().toEpochMilli()
                val millis = minOf(b,boundary)-instant
                plans.getOrPut(day.toEpochDay()) { mutableListOf() }.add(EnergyItem(s,event.title,millis/60_000.0,level))
                instant = boundary; day = next
            } while (instant < b)
        }
        val recorded = mutableMapOf<Long,MutableList<EnergyItem>>()
        val display = history.filter { it.recordedDay >= first }.map { row -> row to snapshotJson.decodeFromString<EnergySubject>(row.subject) }
        val ids = display.mapNotNullTo(hashSetOf()) { (_,s) -> (s as? EnergySubject.Task)?.taskId ?: s.parentSubject()?.taskId }
        val titles = buildMap { for (batch in ids.chunked(900)) for (r in db.plannerDao().tasks(batch)) put(r.id,r.title) }
        for ((r,s) in display) {
            val title = when (s) { is EnergySubject.Task -> titles[s.taskId]; is EnergySubject.Occurrence -> when(val k = s.key) {
                is OccurrenceKey.Course -> k.occurrence.title; is OccurrenceKey.Schedule -> titles[k.scheduleId] ?: RoutineKind.entries.find { it.scheduleId == k.scheduleId }?.label()
            } }
            recorded.getOrPut(r.recordedDay) { mutableListOf() }.add(EnergyItem(s,title,r.actualMinutes?.toDouble() ?: r.plannedMillis?.takeIf { it > 0 }?.div(60_000.0),
                r.feltEffort ?: r.plannedEffort,r.feedback()))
        }
        fun load(items: List<EnergyItem>) = items.sumOf { (it.minutes ?: 0.0)/30 * (it.level?.weight ?: 0) }
        return (first..last).map { day ->
            val planned = plans[day].orEmpty(); val done = recorded[day].orEmpty(); val minutes = done.sumOf { it.minutes ?: 0.0 }
            val coverage = if (minutes > 0 && done.all { it.minutes != null }) done.sumOf { if (it.level != null) it.minutes!! else 0.0 }/minutes else null
            EnergyDayView(revision,day,settings,load(planned),load(done),planned.count { it.level == null },coverage,reviews[day],
                EnergyLearner.capacity(day,samples,reviews),planned,done)
        }
    }
}
