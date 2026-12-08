package io.github.nakanomk.stacklife.energy

import io.github.nakanomk.stacklife.planner.DailyEnergyReview
import io.github.nakanomk.stacklife.planner.EffortLevel.*
import io.github.nakanomk.stacklife.planner.EnergyCapacity
import org.junit.Assert.*
import org.junit.Test

class EnergyLearnerTest {
    private val target = 100L
    private fun sample(day: Long, subject: String = "$day", minutes: Int = 180) = EnergySample(subject, day,
        day * 86_400_000L, minutes * 60_000L, LIGHT, null, null, false, "series", "family", "effort:$subject")
    private fun capacity(rows: List<EnergySample>, reviews: Map<Long, DailyEnergyReview> = rows.associate { it.recordedDay to DailyEnergyReview(3) }) =
        EnergyLearner.capacity(target, rows, reviews)

    @Test fun coldStartThenRecentDaysMoveTheMedianNotTheOutlier() {
        val first = (86L..92).map { sample(it) }
        assertEquals(EnergyCapacity(6), capacity(first.drop(1)))
        assertEquals(EnergyCapacity(7, 6.0, 6.0, 6.0), capacity(first))
        val second = (93L..99).map { sample(it, minutes = 360) }
        assertEquals(EnergyCapacity(13, 12.0, 6.0, 12.0), capacity(first + second.drop(1)))
        assertEquals(EnergyCapacity(14, 12.0, 6.0, 12.0), capacity(first + second))
        val outlier = second.last().copy(actualMinutes = 1380, feltEffort = HEAVY)
        assertEquals(EnergyCapacity(14, 12.0, 6.0, 12.0), capacity((first + second.dropLast(1) + outlier).reversed()))
    }

    @Test fun coverageCountsKnownMinutesNotItemsAndNeverTurnsUnknownPointsIntoZero() {
        val valid = (93L..99).map { sample(it, minutes = 80) }
        val missing = valid.map { it.copy(subject = "other:${it.subject}", plannedMillis = 20 * 60_000L, plannedEffort = null, effortLabelKey = null) }
        assertEquals(7, capacity(valid + missing).samples)
        assertEquals(80.0 / 30, capacity(valid + missing).median!!, 1e-12)
        assertEquals(0, capacity(valid + missing.map { it.copy(actualMinutes = 21) }).samples)
        assertEquals(0, capacity(valid + missing.map { it.copy(plannedMillis = 0) }).samples)
        assertEquals(0, capacity(valid + missing.map { it.copy(plannedMillis = null) }).samples)
        assertEquals(7, capacity(valid + missing.map { it.copy(plannedMillis = 0, actualMinutes = 0) }).samples)
        assertEquals(7, capacity(valid + missing.map { it.copy(plannedMillis = null, excludeFromLearning = true) }).samples)
        assertEquals(0, capacity(valid.map { it.copy(actualMinutes = 0) }).samples)
    }

    @Test fun onlyReviewedEligiblePastDaysWithinWindowContributeAndCorrectionsReplaceEstimates() {
        val rows = listOf(43L, 44L, 45L, 46L, 47L, 48L, 49L, 50L, 51L, 52L, 100L, 101L).map { sample(it).copy(actualMinutes = 60, feltEffort = NORMAL) }
        // Unreviewed day, excluded day, and reviewed rest day do not contribute a spurious zero.
        for ((rating, factor) in listOf(.8, .9, 1.0, 1.1, 1.2).withIndex()) {
            val reviews = rows.associate { it.recordedDay to DailyEnergyReview(rating + 1) }.minus(45L) +
                (46L to DailyEnergyReview(rating + 1, true)) + (70L to DailyEnergyReview(3))
            val c = capacity(rows, reviews)
            assertEquals(7, c.samples)
            assertEquals(4 * factor, c.median!!, 1e-12)
        }
    }

    @Test fun suggestionsUseIndependentLabelsEarliestEffectiveDateAndPreferTheSeries() {
        val inherited = (44L..73).map { sample(it).copy(plannedEffort = HEAVY, effortLabelKey = "shared") }
        fun suggest(rows: List<EnergySample>) = EnergyLearner.suggest(target, "series", "family", rows)
        assertEquals(null to 1, suggest(inherited))
        val later = sample(99L).copy(plannedEffort = HEAVY, effortLabelKey = "shared")
        val feedback = listOf(sample(79).copy(feltEffort = LIGHT, effortLabelKey = "shared"),
            sample(80).copy(feltEffort = LIGHT, effortLabelKey = "shared"))
        val unrelatedSeries = (93L..98).map { sample(it, "other:$it").copy(seriesKey = "other", feltEffort = NORMAL) }
        assertEquals(LIGHT to 3, suggest(listOf(later) + unrelatedSeries + feedback + inherited.reversed()))
        // A correction replaces the one feedback label and changes the weighted median, not the count.
        assertEquals(HEAVY to 3, suggest(inherited + feedback.take(1) + feedback.last().copy(feltEffort = HEAVY)))
    }

    @Test fun familySuggestionsRequireFiveUserLabelsAcrossThreeDaysNoTargetOrFutureLeakage() {
        val base = listOf(98L, 98L, 99L, 99L, 99L).mapIndexed { n, d -> sample(d, "label:$n").copy(feltEffort = NORMAL) }
        fun suggest(rows: List<EnergySample>, family: String = "family") = EnergyLearner.suggest(target, null, family, rows)
        assertEquals(null to 5, suggest(base))
        val sufficient = base.dropLast(1) + base.last().copy(recordedDay = 97)
        assertEquals(null to 4, suggest(sufficient.drop(1)))
        assertEquals(NORMAL to 5, suggest(sufficient))
        assertEquals(null to 0, suggest(sufficient, "renamed family"))
        val invalid = listOf(sample(43), sample(100), sample(101), sample(95).copy(effortLabelKey = null),
            sample(96).copy(excludeFromLearning = true, feltEffort = HEAVY))
        assertEquals(null to 4, suggest(sufficient.drop(1) + invalid))
    }

    @Test fun fiftySixDaysByThirtyObservationsReportTrainingTime() {
        val rows = (44L..99).flatMap { day -> (1..30).map { n -> sample(day, "$day:$n", minutes = 30).copy(feltEffort = NORMAL) } }
        val reviews = rows.associate { it.recordedDay to DailyEnergyReview(3) }
        val start = if (java.lang.Boolean.getBoolean("stacklife.measureUnitTests")) System.nanoTime() else null
        val c = EnergyLearner.capacity(target, rows, reviews)
        val suggestion = EnergyLearner.suggest(target, "series", "family", rows)
        if (start != null) println("EnergyLearner 56 days × 30 observations: capacity + suggestion = ${(System.nanoTime() - start) / 1000} µs")
        assertEquals(EnergyCapacity(56, 60.0, 60.0, 60.0), c)
        assertEquals(NORMAL to 1680, suggestion)
    }
}
