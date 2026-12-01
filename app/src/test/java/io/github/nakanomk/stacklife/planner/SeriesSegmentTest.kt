package io.github.nakanomk.stacklife.planner

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class SeriesSegmentTest {
    private val ny = ZoneId.of("America/New_York")
    private val utc = ZoneId.of("UTC")
    private fun day(date: String) = LocalDate.parse(date).toEpochDay()
    private fun millis(value: String) = Instant.parse(value).toEpochMilli()
    private fun onDate(segment: SeriesSegment, date: String, zone: ZoneId, next: Long? = null): List<Pair<Long, ExactInterval>> {
        val d = LocalDate.parse(date)
        return buildList { segment.between(d.atStartOfDay(zone).toInstant().toEpochMilli(),
            d.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(),zone,next) { key, span -> add(key to span) } }
    }

    @Test fun clockGapFoldAndSkippedDateFollowTheSeriesZone() {
        val initial = day("2010-01-01")
        val gap = SeriesSegment(initial,150,ny.id,0)
        val spring = gap.intervalOn(day("2026-03-08"),utc)!!
        assertEquals(ExactInterval(millis("2026-03-08T07:30:00Z"),millis("2026-03-08T07:30:00Z")),spring)
        val fold = gap.copy(minute=90).intervalOn(day("2026-11-01"),utc)!!
        assertEquals(millis("2026-11-01T05:30:00Z"),fold.startMillis)
        val apia = ZoneId.of("Pacific/Apia")
        val local = SeriesSegment(initial,0,null,0)
        assertNull(local.intervalOn(day("2011-12-30"),apia))
        assertEquals(listOf(day("2011-12-31")),onDate(local,"2011-12-31",apia).map { it.first })
        assertEquals(listOf(day("2011-12-30")),onDate(local,"2011-12-30",utc).map { it.first })
    }

    @Test fun crossingMidnightRetainsOriginalDayAcrossACutoverAndLastDate() {
        val old = SeriesSegment(day("2026-09-01"),23*60,null,26*60,day("2026-09-10"))
        val actual = onDate(old,"2026-09-05",utc,next=day("2026-09-05"))
        assertEquals(listOf(day("2026-09-03"),day("2026-09-04")),actual.map { it.first })
        assertEquals(millis("2026-09-05T01:00:00Z"),actual.first().second.endMillis)
        assertTrue(onDate(old,"2026-09-13",utc).isEmpty())
        val midnight = old.copy(minute=0,minutes=0)
        val one = onDate(midnight,"2026-09-10",utc).single()
        assertTrue(one.second.point); assertEquals(day("2026-09-10"),one.first)
        assertTrue(onDate(midnight,"2026-09-11",utc).isEmpty())
    }

    private fun dates(segment: SeriesSegment, from: String, through: String, reverse: Boolean = false): List<String> = buildList {
        segment.starts(day(from)*86_400_000L,(day(through)+1)*86_400_000L-1,utc,null,reverse) { key,_ -> add(LocalDate.ofEpochDay(key).toString()); true }
    }

    @Test fun twoWeekPhaseIsIndependentOfWindowAndDirection() {
        val r=SeriesSegment(day("2026-09-07"),0,"UTC",0,rule=RepeatRule(RepeatUnit.WEEKLY,2,9))
        val expected=listOf("2026-09-07","2026-09-10","2026-09-21","2026-09-24","2026-10-05","2026-10-08")
        assertEquals(expected,dates(r,expected.first(),expected.last())); assertEquals(expected.reversed(),dates(r,expected.first(),expected.last(),true))
        assertEquals(expected[2],dates(r,"2026-09-11",expected.last()).first()); assertEquals(expected[1],dates(r,expected.first(),"2026-09-11",true).first())
        val far = LocalDate.of(2026,9,7).plusWeeks(2L*150000)
        assertEquals(listOf(far.toString(),far.plusDays(3).toString()),dates(r,far.toString(),far.plusDays(13).toString()))
    }
    @Test fun monthlyOrdinalLeapYearAndCountSkipInvalidDatesWithoutRestartingAtCuts() {
        val r=SeriesSegment(day("2026-01-31"),0,"UTC",10,rule=RepeatRule(RepeatUnit.MONTHLY,end=RepeatEnd.Count(3)))
        assertEquals(listOf("2026-01-31","2026-03-31","2026-05-31"),dates(r,"2026-01-01","2026-12-31"))
        assertEquals(listOf("2026-05-31","2026-03-31"),dates(r.copy(fromDay=day("2026-03-01")),"2026-01-01","2026-12-31",true))
        val monthly=SeriesSegment(day("2026-02-09"),0,"UTC",0,rule=RepeatRule(RepeatUnit.MONTHLY,weekdayMask=1,monthOrdinal=2))
        assertEquals(listOf("2026-02-09","2026-03-09","2026-04-13"),dates(monthly,"2026-02-01","2026-04-30"))
        val leap=SeriesSegment(day("2096-02-29"),0,"UTC",0,rule=RepeatRule(RepeatUnit.YEARLY,end=RepeatEnd.Count(2)))
        assertEquals(listOf("2096-02-29","2104-02-29"),dates(leap,"2096-01-01","2112-01-01"))
        val skip=SeriesSegment(day("2011-12-29"),0,"Pacific/Apia",0,rule=RepeatRule(RepeatUnit.DAILY,end=RepeatEnd.Count(3)))
        assertEquals(listOf("2011-12-29","2011-12-31"),dates(skip,"2011-12-28","2012-01-02"))
    }

    @Test fun remoteWindowReturnsOnlyTheIntersectingOccurrenceNotTheSeriesPrefix() {
        val segment = SeriesSegment(day("0001-01-01"),23*60+59,"Asia/Shanghai",0)
        val end = onDate(segment,"9999-12-30",ZoneId.of("Asia/Shanghai")).single()
        assertEquals(day("9999-12-30"),end.first)
        val utcMillis = Instant.parse("9999-12-30T15:59:00Z").toEpochMilli()
        assertEquals(ExactInterval(utcMillis,utcMillis),end.second)
        assertFalse(end.second.intersects(utcMillis-1,utcMillis))
        assertTrue(end.second.intersects(utcMillis,utcMillis+1))
        val longEvent = segment.copy(minutes=24*60)
        assertEquals(Duration.ofDays(1).toMillis(),longEvent.intervalOn(end.first,utc)!!.let { it.endMillis-it.startMillis })
        assertNull(segment.intervalOn(day("9999-12-31") + 1, utc))
        segment.between(Long.MAX_VALUE - 1, Long.MAX_VALUE, utc, null) { _, _ -> fail("Outside the civil-date picker domain") }
        assertThrows(IllegalArgumentException::class.java) { segment.copy(zone = "+14:00") }
    }
}
