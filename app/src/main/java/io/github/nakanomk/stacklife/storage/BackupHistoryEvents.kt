package io.github.nakanomk.stacklife.storage

import io.github.nakanomk.stacklife.assistant.ChatEvent
import io.github.nakanomk.stacklife.courses.TermSpec
import io.github.nakanomk.stacklife.courses.problem
import io.github.nakanomk.stacklife.graphs.GoalDag
import io.github.nakanomk.stacklife.planner.*
import java.time.LocalDate
import java.time.ZoneId

/** A stored event cannot execute, but every side must still be safe to open in ChangePreview. Do
 * not resolve historical IDs against live tables: removal or rescheduling does not edit history. */
internal fun validateBackupEvent(event:ChatEvent) {
    fun date(day:Long) { require(LocalDate.ofEpochDay(day).year in 1..9999) }
    fun course(c:CourseOccurrenceId) { require(c.termId.isNotBlank() && c.source.isNotBlank() && c.week in 1..53 && c.day in 1..7 && c.firstPeriod>0 && c.lastPeriod>=c.firstPeriod && c.title.isNotBlank()) }
    fun key(k:OccurrenceKey) { when(k) {
        is OccurrenceKey.Course -> course(k.occurrence); is OccurrenceKey.Schedule -> { require(k.scheduleId.isNotBlank()); k.originalDay?.let(::date) }
    } }
    fun nodes(ns:List<GraphNode>) {
        val ids=HashSet<String>(); for(n in ns) { require(n.id.isNotBlank() && ids.add(n.id) && n.title.isNotBlank() && n.minutes>=0 && n.x.isFinite() && n.y.isFinite()); require(n.steps.validatedSteps(template=n.link==null)==n.steps); (n.link as? GraphLink.Occurrence)?.let { date(it.originalDate) } }
    }
    fun overlap(o:Overlap) { require(o.endMillis>=o.startMillis); o.course?.let(::course) }
    fun schedule(s:ScheduleSummary) {
        require(s.id.isNotBlank() && (s.role == null || s.role.scheduleId == s.id))
        when (val p=s.pattern) {
            is SchedulePattern.Once -> { require(s.role==null); validInterval(p.interval) }
            is SchedulePattern.Series -> require(p.segments.all { it.validFor(s.role) })
        }
    }
    fun snapshot(s:ChangeSnapshot?) { when(s) {
        null,is AppearanceSnapshot,is RestorePolicySnapshot,is KeepRestoredFramesSnapshot -> Unit
        is TaskSnapshot -> require(s.title.isNotBlank() && s.minutes>=0 && s.steps.validatedSteps()==s.steps)
        is QueueSnapshot -> require(s.items.all { it.id.isNotBlank() && it.title.isNotBlank() } && s.items.map { it.id }.distinct().size==s.items.size)
        is GraphOrderSnapshot -> require(s.items.size == 2 && s.items[0].id != s.items[1].id && s.items.all { it.id.isNotBlank() && it.title.isNotBlank() })
        is FrameSnapshot -> for(i in s.items) {
            require(i.originalPosition>=0 && i.minutes>=0 && i.title.isNotBlank() && i.steps.validatedSteps()==i.steps)
            i.occurrenceDay?.let(::date); i.schedule?.let(::schedule); require((i.startMillis==null)==(i.endMillis==null))
            if(i.startMillis!=null) validInterval(ExactInterval(i.startMillis,requireNotNull(i.endMillis)))
            if(i.pendingOccurrence) require(i.referenceOnly && i.occurrenceDay!=null && i.startMillis==null && i.schedule?.pattern is SchedulePattern.Series && i.schedule.role==null)
        }
        is GraphSnapshot -> { nodes(s.nodes); GoalDag(s.nodes.associateBy { it.id },s.edges) }
        is GoalGenerationSnapshot -> { require(s.order.isNotEmpty()); nodes(s.order) }
        is CountdownSnapshot -> require(s.value.problem()==null)
        is ScheduleSnapshot -> { ZoneId.of(s.zone); require(s.startMillis<=s.endMillis); s.overlaps.forEach(::overlap) }
        is SeriesSnapshot -> { require(s.explicitExceptions>=0); schedule(s.schedule); s.first?.let(::validInterval) }
        is OccurrenceSnapshot -> {
            ZoneId.of(s.zone); key(s.key); s.interval?.let(::validInterval)
            s.pendingFrom?.let { require(s.interval==null && (s.key as? OccurrenceKey.Schedule)?.originalDay!=null); validInterval(it) }
            s.overlapCount?.let { require(it>=0 && s.interval!=null) }
        }
        is EnergyChangeSnapshot -> {
            s.day?.let(::date)
            when(val who=s.subject) {
                is EnergySubject.Task -> require(who.taskId.isNotBlank())
                is EnergySubject.Occurrence -> { key(who.key); require(who.canonical()==who) }
                null -> Unit
            }
            s.feedback?.let { f ->
                date(f.recordedDay); val d=LocalDate.ofEpochDay(f.recordedDay); val z=ZoneId.of(f.zoneId)
                val length=java.time.Duration.between(d.atStartOfDay(z),d.plusDays(1).atStartOfDay(z)).toMinutes()
                require(f.actualMinutes==null || f.actualMinutes.toLong() in 0..length)
            }
            require(s.observationCount?.let { it>=0 }!=false && s.reviewCount?.let { it>=0 }!=false)
        }
        is ReminderSnapshot -> { val who=s.subject; if(who is ReminderSubject.Occurrence) key(who.key) }
        is RoutineTimeSnapshot -> require(s.minute==null || s.minute in 0..1439)
        is RoutineCompletionSnapshot -> date(s.epochDay)
        is CourseCompletionSnapshot -> course(s.occurrence)
        is CourseSetSnapshot -> {
            ZoneId.of(s.zone); val term=TermSpec(s.termId,LocalDate.ofEpochDay(s.firstMonday),s.weeks,s.initial,s.switchDay?.let(LocalDate::ofEpochDay)); require(term.problem()==null)
            for(m in s.meetings) { course(CourseOccurrenceId.of(s.termId,s.source,m)); require(m.week<=s.weeks && m.endMillis>m.startMillis) }
            for(c in s.conflicts) { course(c.occurrence); require(c.endMillis>=c.startMillis); overlap(c.other) }
            for(pair in s.replacements) { course(pair.old); course(pair.new) }
            require(s.conflictCount>=s.conflicts.size && s.cancelledReminders>=0)
        }
    } }
    for(change in event.changes) { require(change.entityId.isNotBlank() && (change.before!=null || change.after!=null));
        if(change.before is AppearanceSnapshot || change.after is AppearanceSnapshot) require(change.before is AppearanceSnapshot && change.after is AppearanceSnapshot)
        snapshot(change.before); snapshot(change.after)
    }
}
