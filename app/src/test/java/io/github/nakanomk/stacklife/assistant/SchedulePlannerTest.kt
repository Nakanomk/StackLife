package io.github.nakanomk.stacklife.assistant

import io.github.nakanomk.stacklife.planner.*
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SchedulePlannerTest {
    private fun span(a: Long, b: Long) = ExactInterval(a,b)
    private val zone = ZoneId.of("America/New_York")
    private fun window(first: String, last: String = first) = PlanningWindow(LocalDate.parse(first), LocalDate.parse(last), zone)
    private inline fun rejected(block: () -> Unit) { try { block(); fail("Expected rejection") } catch (_: IllegalArgumentException) {} }

    @Test fun releasingOneOffDoesNotReleaseAnotherEventsOverlapOrConsumePointEvents() {
        val calendar = SchedulePlanner.from(listOf(span(10,20),span(10,15),span(20,25),span(28,28)))
        assertEquals(listOf(span(10,25)), calendar.busy())
        calendar.change(span(10,20), -1)
        assertEquals(listOf(span(10,15),span(20,25)), calendar.busy())
        val w = listOf(span(10,30))
        assertEquals(span(15,20), calendar.earliest(w,5,12)); assertEquals(span(25,30), calendar.earliest(w,5,16))
        assertNull(calendar.earliest(w,6,16)); assertEquals(span(12,12),calendar.earliest(w,0,12))
        assertNull(calendar.earliest(w,0,30)); assertNull(calendar.earliest(emptyList(),1,10))
        calendar.change(span(15,20),1)
        assertEquals(listOf(span(10,25)), calendar.busy())
        assertEquals(span(26,28),calendar.earliest(listOf(span(40,50),span(26,30)),2,0))
    }

    @Test fun civilDayOffsetsAreCheckedAndDurationUsesElapsedTimeAcrossBothDstTransitions() {
        val spring = window("2026-03-08")
        val w = spring.interval("2026-03-08T01:45:00-05:00","2026-03-08T03:15:00-04:00")
        assertEquals(30 * 60_000L, w.endMillis - w.startMillis)
        rejected { spring.interval("2026-03-08T02:15:00-05:00","2026-03-08T03:30:00-04:00") }
        rejected { spring.interval("2026-03-08T01:15:00+00:00","2026-03-08T03:30:00-04:00") }
        val fall = window("2026-11-01")
        val overlap = fall.interval("2026-11-01T01:15:00-04:00","2026-11-01T01:15:00-05:00")
        assertEquals(60 * 60_000L, overlap.endMillis - overlap.startMillis)
        rejected { fall.interval("2026-11-01T23:45:00-05:00","2026-11-02T00:01:00-05:00") }
        val week = window("2026-10-30","2026-11-05")
        val cross = week.interval("2026-10-31T23:45:00-04:00","2026-11-01T01:15:00-05:00")
        assertEquals(150 * 60_000L, cross.endMillis - cross.startMillis)
        rejected { window("2026-10-30","2026-11-06") }
    }

    @Test fun busyBoundsCountOriginalOccurrenceKeysNotDailyCopiesAndRetainCompletedOccupancy() = runBlocking {
        val range = window("2026-12-03","2026-12-04")
        val midnight = PlannerQuery.Day(range.through, zone).startMillis
        fun event(i: Int) = AgendaOccurrence(OccurrenceKey.Schedule("s$i",range.from.toEpochDay()), "", "", midnight-1000, midnight+1000, true,1)
        val rows = (0 until 4096).map(::event)
        val facts = PlanningFacts.read(range) { q -> DayPlan(q,7,emptyList(),rows) }
        assertEquals(listOf(span(midnight-1000,midnight+1000)), facts.busy)
        rejected { PlanningFacts.read(range) { q -> DayPlan(q,7,emptyList(),if (q.date==range.from) rows else listOf(event(4096))) } }
        rejected { PlanningFacts.read(range) { q -> DayPlan(q,q.date.toEpochDay(),emptyList(),emptyList()) } }
    }
}
