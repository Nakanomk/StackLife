package io.github.nakanomk.stacklife.energy

import io.github.nakanomk.stacklife.planner.DailyEnergyReview
import io.github.nakanomk.stacklife.planner.EffortLevel
import io.github.nakanomk.stacklife.planner.EnergyCapacity
import kotlin.math.pow

/** One active observation per canonical subject; frozen fields never follow later edits to its source. */
internal data class EnergySample(val subject: String, val recordedDay: Long, val completedAtMillis: Long,
    val plannedMillis: Long?, val plannedEffort: EffortLevel?, val actualMinutes: Int?, val feltEffort: EffortLevel?,
    val excludeFromLearning: Boolean, val seriesKey: String?, val familyKey: String, val effortLabelKey: String?)

internal object EnergyLearner {
    private const val WINDOW = 56
    private val weights = DoubleArray(WINDOW + 1) { 2.0.pow(-it / 14.0) }
    private val reviewFactors = doubleArrayOf(.8, .9, 1.0, 1.1, 1.2)
    private class Day {
        var unknownDuration = false
        var totalMillis = 0L
        var ratedMillis = 0L
        var load = 0.0
    }
    private data class Candidate(val day: Long, val capacity: Double, val weight: Double)

    fun capacity(targetDay: Long, observations: List<EnergySample>, reviews: Map<Long, DailyEnergyReview>): EnergyCapacity {
        val days = arrayOfNulls<Day>(WINDOW + 1)
        for (sample in observations) {
            val age = targetDay - sample.recordedDay
            if (age !in 1L..WINDOW.toLong() || sample.excludeFromLearning || reviews[sample.recordedDay]?.excludeFromLearning != false) continue
            val index = age.toInt()
            val day = days[index] ?: Day().also { days[index] = it }
            val millis = sample.actualMinutes?.let { it * 60_000L } ?: sample.plannedMillis?.takeIf { it > 0 }
            if (millis == null) { day.unknownDuration = true; continue }
            day.totalMillis += millis
            val effort = sample.feltEffort ?: sample.plannedEffort ?: continue
            day.ratedMillis += millis
            day.load += millis / 1_800_000.0 * effort.weight
        }
        val candidates = mutableListOf<Candidate>()
        for (age in 1..WINDOW) {
            val day = days[age] ?: continue
            if (day.unknownDuration || day.ratedMillis == 0L || day.ratedMillis < day.totalMillis * .8) continue
            val date = targetDay - age
            val rating = reviews.getValue(date).rating
            candidates += Candidate(date, day.load * reviewFactors[rating - 1], weights[age])
        }
        if (candidates.size < 7) return EnergyCapacity(candidates.size)
        candidates.sortWith(compareBy<Candidate> { it.capacity }.thenBy { it.day })
        val total = candidates.sumOf { it.weight }
        fun quantile(q: Double): Double {
            var cumulative = 0.0
            for (c in candidates) {
                cumulative += c.weight
                if (cumulative >= total * q) return c.capacity
            }
            return candidates.last().capacity
        }
        return EnergyCapacity(candidates.size, quantile(.5), quantile(.25), quantile(.75))
    }

    fun suggest(targetDay: Long, seriesKey: String?, familyKey: String, observations: List<EnergySample>): Pair<EffortLevel?, Int> {
        // An inherited assignment has one vote, regardless of how often its series repeats. Independent
        // feedback replaces the assignment on that observation, not on its siblings. Keep key spaces separate.
        val assignments = HashMap<String, EnergySample>()
        val series = Votes()
        val family = Votes()
        fun consider(s: EnergySample, effort: EffortLevel) {
            val weight = weights[(targetDay - s.recordedDay).toInt()]
            if (seriesKey != null && s.seriesKey == seriesKey) series.add(s.recordedDay, effort, weight)
            if (s.familyKey == familyKey) family.add(s.recordedDay, effort, weight)
        }
        for (s in observations) {
            if (targetDay - s.recordedDay !in 1L..WINDOW.toLong() || s.excludeFromLearning) continue
            if (s.feltEffort != null) { consider(s, s.feltEffort); continue }
            val key = s.effortLabelKey ?: continue
            if (s.plannedEffort == null) continue
            val first = assignments[key]
            if (first == null || s.completedAtMillis < first.completedAtMillis ||
                (s.completedAtMillis == first.completedAtMillis && s.subject < first.subject)) assignments[key] = s
        }
        for (s in assignments.values) consider(s, requireNotNull(s.plannedEffort))
        return when {
            series.count >= 3 -> series.median() to series.count
            family.count >= 5 && family.days.size >= 3 -> family.median() to family.count
            else -> null to maxOf(series.count, family.count)
        }
    }

    private class Votes {
        var count = 0
        val days = mutableSetOf<Long>()
        val mass = DoubleArray(EffortLevel.entries.size)
        fun add(day: Long, effort: EffortLevel, weight: Double) { count++; days += day; mass[effort.ordinal] += weight }
        fun median(): EffortLevel {
            val half = mass.sum() * .5
            var cumulative = 0.0
            return EffortLevel.entries.first { cumulative += mass[it.ordinal]; cumulative >= half }
        }
    }
}
