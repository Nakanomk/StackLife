package io.github.nakanomk.stacklife.storage

import io.github.nakanomk.stacklife.i18n.uiText
import io.github.nakanomk.stacklife.planner.*
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.Normalizer
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlinx.serialization.json.*

internal data class EnergyFact(val title: String, val plannedMillis: Long?, val seriesKey: String?, val familyKey: String)
private val whitespace = Regex("[\\p{Z}\\s]+")
private fun normalized(s: String) = Normalizer.normalize(s,Normalizer.Form.NFKC).lowercase(Locale.ROOT).trim().replace(whitespace," ")
private fun hash(tuple: JsonArray): String = MessageDigest.getInstance("SHA-256").digest(tuple.toString().toByteArray(StandardCharsets.UTF_8)).toHexString()
internal fun taskFact(t: TaskRow, millis: Long?, series: Boolean): EnergyFact {
    val bucket = when (t.minutes) { in 0..15 -> 0; in 16..45 -> 1; in 46..90 -> 2; else -> 3 }
    return EnergyFact(t.title,millis,if (series) t.id else null,hash(buildJsonArray { add("task");add(normalized(t.title));add(t.icon.name);add(bucket) }))
}
internal fun courseFact(c: CourseOccurrenceId, millis: Long): EnergyFact {
    val key = hash(buildJsonArray { add("course");add(c.termId);add(c.source);add(c.title);add(c.day);add(c.firstPeriod);add(c.lastPeriod);add(c.room) })
    return EnergyFact(c.title,millis,key,key)
}
internal fun EnergySubject.taskIdentity():String? = when(this) {
    is EnergySubject.Task -> taskId
    is EnergySubject.Occurrence -> (key as? OccurrenceKey.Schedule)?.scheduleId
}
internal fun EnergySubject.parentSubject(): EnergySubject.Task? = ((this as? EnergySubject.Occurrence)?.key as? OccurrenceKey.Schedule)
    ?.takeIf { it.originalDay != null && RoutineKind.entries.none { role -> role.scheduleId == it.scheduleId } }?.let { EnergySubject.Task(it.scheduleId) }
internal fun EnergySubject.canonical(): EnergySubject = if (this is EnergySubject.Occurrence) key.energySubject() else this
internal fun effortLabelKey(subjectKey: String, version: Long): String = hash(buildJsonArray { add(subjectKey);add(version) })
internal fun EnergyFeedback.validate(clock: Clock) {
    val date = LocalDate.ofEpochDay(recordedDay); val zone = ZoneId.of(zoneId)
    require(date.year in 1..9999 && date <= LocalDate.now(clock.withZone(zone))) { uiText("Choose today or a past date.","请选择今天或过去的日期。") }
    val minutes = Duration.between(date.atStartOfDay(zone),date.plusDays(1).atStartOfDay(zone)).toMinutes()
    require(actualMinutes == null || actualMinutes.toLong() in 0..minutes) { uiText("Actual minutes must fit this local day.","实际分钟不能超出该当地日的长度。") }
}
