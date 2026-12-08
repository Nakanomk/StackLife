package io.github.nakanomk.stacklife.storage

import io.github.nakanomk.stacklife.i18n.uiText
import io.github.nakanomk.stacklife.planner.*
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Holds only explicit user transitions. A migrated completion row is not a completion intent. */
internal class EnergyDraft(private val dao: EnergyDao, private val revision: Long, private val clock: Clock) {
    private val initial by lazy(LazyThreadSafetyMode.NONE) { dao.settings()?.view() ?: EnergySettings() }
    private var settings: EnergySettings? = null
    private val efforts = linkedMapOf<String,EnergyEffortRow?>()
    private val observations = linkedMapOf<String,EnergyObservationRow?>()
    private val days = linkedMapOf<Long,EnergyDayRow?>()
    private val transitions = linkedMapOf<String,EnergyTransition>()
    private val originalCompletion = mutableMapOf<String,Boolean>()
    private var cleared = false
    private fun effort(key: String) = if (key in efforts) efforts[key] else dao.effort(key)
    private fun observation(key: String) = if (key in observations) observations[key] else if (cleared) null else dao.observation(key)
    fun settings(value: EnergySettings) { settings = value }
    fun assign(subject: EnergySubject, level: EffortLevel?) {
        val key = subject.storageKey()
        val previous = effort(key)
        if (previous?.level == level) return
        efforts[key] = level?.let {
            val version = maxOf(revision, Math.addExact(previous?.updatedRevision ?: -1L,1))
            EnergyEffortRow(key,it,version,effortLabelKey(key,version),subject.taskIdentity())
        }
    }
    fun prune(roots: Set<String>, exists: (EnergySubject) -> Boolean) {
        if (roots.isEmpty()) return
        fun retire(key: String) {
            val subject = snapshotJson.decodeFromString<EnergySubject>(key)
            if (!exists(subject)) efforts[key] = null
        }
        for (batch in roots.chunked(900)) for (row in dao.rootEfforts(batch)) if (row.subject !in efforts) retire(row.subject)
        for ((key,row) in efforts) if (row != null && row.rootId in roots) retire(key)
    }
    fun review(day: Long, zoneId: String, value: DailyEnergyReview?) {
        val date = LocalDate.ofEpochDay(day); val zone = ZoneId.of(zoneId)
        require(date.year in 1..9999 && date <= LocalDate.now(clock.withZone(zone))) { uiText("Choose today or a past date.","请选择今天或过去的日期。") }
        days[day] = value?.let { EnergyDayRow(day,zoneId,it.rating,it.excludeFromLearning,0) }
    }
    fun correct(subject: EnergySubject, value: EnergyFeedback) {
        val key = subject.storageKey(); val old = observation(key)?.takeIf { it.cancelledAtMillis == null }
            ?: throw InvalidCommand(uiText("No active completion was recorded for this event.","这项事件没有可纠正的有效完成记录。"))
        value.validate(clock)
        if (old.feedback() != value) observations[key] = old.copy(recordedDay=value.recordedDay,zoneId=value.zoneId,
            actualMinutes=value.actualMinutes,feltEffort=value.feltEffort,excludeFromLearning=value.excludeFromLearning,revision=revision)
    }
    fun clear() { cleared = true; observations.clear(); days.clear(); transitions.clear(); originalCompletion.clear() }
    fun transition(subject: EnergySubject, was: Boolean, done: Boolean, source: () -> EnergyFact?) {
        if (was == done) return
        val key = subject.storageKey(); val first = originalCompletion.getOrPut(key) { was }
        if (first == done) { transitions.remove(key); return }
        if (!done) {
            if (observation(key)?.let { it.cancelledAtMillis == null } == true) transitions[key] = EnergyTransition(null,null)
            return
        }
        if (!(settings ?: initial).enabled) return
        val assignment = effort(key) ?: subject.parentSubject()?.let { effort(it.storageKey()) }
        val schedule = (subject as? EnergySubject.Occurrence)?.key as? OccurrenceKey.Schedule
        if (assignment == null && RoutineKind.entries.any { it.scheduleId == schedule?.scheduleId }) return
        source()?.let { transitions[key] = EnergyTransition(it,assignment) }
    }
    fun courses(writes: List<CourseWrites>) {
        val links = writes.flatMap { it.links }.filter { it.old != it.new }
        fun key(id: CourseOccurrenceId) = EnergySubject.Occurrence(OccurrenceKey.Course(id)).storageKey()
        val moves = links.associate { key(it.old) to key(it.new) }
        require(moves.values.toSet().size == moves.size) { uiText("Course energy identities conflict.","课程精力身份冲突。") }
        val labels = moves.keys.associateWith(::effort)
        val facts = moves.keys.associateWith { observation(it)?.takeIf { row -> row.cancelledAtMillis == null } }
        val intents = moves.keys.associateWith { transitions.remove(it) }
        for ((src,dst) in moves) {
            if (dst !in moves && (observation(dst)?.let { it.cancelledAtMillis == null } == true ||
                    labels[src] != null && effort(dst) != null)) throw InvalidCommand(uiText("The replacement class already has a different energy record.","目标课次已有不同精力记录，未覆盖。"))
            if (labels[src] != null) efforts[src] = null
            if (facts[src] != null) observations[src] = null
        }
        for ((src,dst) in moves) {
            labels[src]?.let { efforts[dst] = it.copy(subject=dst) }; facts[src]?.let { observations[dst] = it.copy(subject=dst) }
            intents[src]?.let { transitions[dst] = it }
        }
        for (w in writes) {
            val added = w.added.mapTo(hashSetOf()) { key(it.key()) }
            for (row in w.removed) { val k = key(row.key()); if (k !in added && k !in moves && effort(k) != null) efforts[k] = null }
        }
    }
    fun finish(changes: MutableList<PlannerChange>): EnergyWrites {
        fun diff(key: String, a: EnergyChangeSnapshot?, b: EnergyChangeSnapshot?) { if (a != b) changes.add(PlannerChange("energy:$key",a,b)) }
        settings?.let { diff("settings",EnergyChangeSnapshot(settings=initial),EnergyChangeSnapshot(settings=it)) }
        for ((k,e) in efforts) {
            val s = snapshotJson.decodeFromString<EnergySubject>(k)
            diff(k,dao.effort(k)?.let { EnergyChangeSnapshot(subject=s,level=it.level) },e?.let { EnergyChangeSnapshot(subject=s,level=it.level) })
        }
        for ((k,row) in days) diff("day:$k",dao.day(k)?.let { EnergyChangeSnapshot(day=k,review=it.review()) },row?.let { EnergyChangeSnapshot(day=k,review=it.review()) })
        for ((k,row) in observations) {
            val s = snapshotJson.decodeFromString<EnergySubject>(k)
            diff("observation:$k",dao.observation(k)?.let { EnergyChangeSnapshot(subject=s,feedback=it.feedback()) },row?.let { EnergyChangeSnapshot(subject=s,feedback=it.feedback()) })
        }
        if (cleared) diff("learning",EnergyChangeSnapshot(observationCount=dao.observationCount(),reviewCount=dao.dayCount()),EnergyChangeSnapshot(observationCount=0,reviewCount=0))
        return EnergyWrites(settings,cleared,efforts,days,observations,transitions,revision)
    }
}
internal data class EnergyTransition(val completed: EnergyFact?, val assignment: EnergyEffortRow?)
internal class EnergyWrites(private val settings: EnergySettings?,private val cleared: Boolean,private val efforts: Map<String,EnergyEffortRow?>,
    private val days: Map<Long,EnergyDayRow?>,private val observations: Map<String,EnergyObservationRow?>,
    private val transitions: Map<String,EnergyTransition>,private val revision: Long) {
    val observedKeys get() = transitions.keys
    val effortKeys get() = efforts.keys
    fun apply(dao: EnergyDao, clock: Clock) {
        val now = clock.millis(); val zone = clock.zone
        settings?.let { dao.put(EnergySettingsRow(enabled=it.enabled,manualCapacityUnits=it.manualCapacityUnits,showOverload=it.showOverload)) }
        if (cleared) { dao.clearObservations();dao.clearDays() }
        for ((key,value) in efforts) if (value == null) dao.removeEffort(key) else dao.put(value)
        for ((key,value) in observations) if (value == null) dao.removeObservation(key) else dao.put(value)
        for ((day,value) in days) if (value == null) dao.removeDay(day) else dao.put(value.copy(updatedAtMillis=now))
        for ((key,t) in transitions) {
            val f = t.completed
            if (f == null) dao.observation(key)?.let { dao.put(it.copy(cancelledAtMillis=now,revision=revision)) }
            else dao.put(EnergyObservationRow(key,now,null,Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toEpochDay(),zone.id,
                f.plannedMillis,t.assignment?.level,null,null,false,f.seriesKey,f.familyKey,t.assignment?.labelKey,revision))
        }
    }
}
