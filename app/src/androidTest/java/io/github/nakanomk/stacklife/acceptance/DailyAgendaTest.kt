package io.github.nakanomk.stacklife.acceptance

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.nakanomk.stacklife.courses.*
import io.github.nakanomk.stacklife.planner.*
import io.github.nakanomk.stacklife.planner.PlannerCommand.*
import io.github.nakanomk.stacklife.storage.nextReminderGroup
import java.time.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DailyAgendaTest {
    @get:Rule val store = WorkspaceFixture()
    private val monday = LocalDate.of(2026, 9, 7)
    private suspend fun day(date: LocalDate = monday, zone: ZoneId = campusZone) = store.api.observe(PlannerQuery.Day(date, zone)).first() as DayPlan

    @Test fun newPastPointDisclosesItsExpiredDefaultButDoesNotScheduleDelivery() = runBlocking {
        val point = System.currentTimeMillis() - 60_000L
        val proposal = store.proposal(TaskAdd(TaskInput("Past", ref = "p")),
            SetSchedule("@p", SchedulePattern.Once(ExactInterval(point, point))))
        val notice = proposal.changes.mapNotNull { it.after as? ReminderSnapshot }.single()
        assertEquals(setOf(initialReminder.id), notice.expiredRuleIds)
        assertTrue(store.api.commit(proposal.proposalId) is CommitResult.Applied)
        assertTrue(store.db.nextReminderGroup(point + 1, ZoneId.systemDefault()).isEmpty())
    }

    @Test fun undoRestoresOriginalQueuePositionOrFrameButNeverRevivesDeletedHistory() = runBlocking {
        val start = monday.atTime(9, 0).atZone(campusZone).toOffsetDateTime()
        store.apply(TaskAdd(TaskInput("A")), TaskAdd(TaskInput("B", ref = "b")), exact("@b", start, 30), TaskAdd(TaskInput("C")))
        val original = store.state().queue
        val b = original[1].id
        suspend fun tick(done: Boolean) = store.apply(SetOccurrenceCompletion(OccurrenceKey.Schedule(b),done,day().revision))
        tick(true); assertEquals(Owner.DONE,day().occurrences.single().owner)
        tick(false); assertEquals(original, store.state().queue)
        store.apply(FramePush("暂停", listOf(b))); val frame = store.state().frames.single()
        assertTrue(store.api.preview(listOf(DeleteFrameHistory(listOf(frame.id)))) is PreviewResult.Rejected)
        tick(true); val staleDelete = store.proposal(DeleteFrameHistory(listOf(frame.id)))
        tick(false); assertEquals(frame, store.state().frames.single())
        assertEquals(CommitFailure.STALE_PREVIEW, (store.api.commit(staleDelete.proposalId) as CommitResult.Rejected).code)
        tick(true); store.apply(DeleteFrameHistory(listOf(frame.id)))
        store.reopen(); tick(false)
        assertTrue(store.state().frames.isEmpty()); assertEquals(listOf("A", "C", "B"), store.state().queue.map { it.title })
        assertEquals(start.toInstant().toEpochMilli(),day().occurrences.single().startMillis); assertEquals(b,day().occurrences.single().taskId)
    }

    @Test fun returningOneOffsIsAtomicRespectsRestoreOrderAndHasNoPartialUndo() = runBlocking {
        val start = monday.atTime(9,0).atZone(campusZone).toOffsetDateTime()
        store.apply(KeepRestoredFrames(false),TaskAdd(TaskInput("Left")),TaskAdd(TaskInput("Middle",ref="m")),
            exact("@m",start,10),TaskAdd(TaskInput("Right")))
        val initial = store.state(); val mid = initial.queue[1]
        store.apply(ReturnScheduledTaskToTray(OccurrenceKey.Schedule(mid.id),initial.revision))
        assertEquals(initial.queue.map { if (it.id == mid.id) it.copy(schedule=null) else it },store.state().queue)
        for (policy in RestorePolicy.entries) {
            val input = TaskInput("Held $policy",ref="h",steps=listOf(TaskStep("check","Ready",true)))
            store.apply(SetRestorePolicy(policy),TaskAdd(input),exact("@h",start,20),FramePush("frame $policy",listOf("@h")))
            val before = store.state(); val frame = before.frames.single(); val task = frame.items.single().current!!
            val key = OccurrenceKey.Schedule(task.id)
            val stale = store.proposal(ReturnScheduledTaskToTray(key,before.revision))
            store.apply(TaskEdit(task.id,notes="Keep me",expectedFrameId=frame.id))
            assertEquals(CommitFailure.STALE_PREVIEW,(store.api.commit(stale.proposalId) as CommitResult.Rejected).code)
            assertEquals(task.schedule,store.state().frames.single().items.single().current!!.schedule)
            store.apply(SetOccurrenceCompletion(key,true))
            val done = store.state(); assertTrue(store.api.preview(listOf(ReturnScheduledTaskToTray(key,done.revision))) is PreviewResult.Rejected)
            val p = store.proposal(SetOccurrenceCompletion(key,false,done.revision),ReturnScheduledTaskToTray(key,done.revision))
            val receipt = store.api.commit(p.proposalId) as CommitResult.Applied
            assertNull(receipt.expiresAtElapsed); assertTrue(store.api.applyWorkspaceReceipt(receipt.requestId,WorkspaceReceiptAction.UNDO) is CommitResult.Rejected)
            val after = store.state(); val restored = task.copy(notes="Keep me",schedule=null)
            assertTrue(after.frames.isEmpty()); assertEquals(if (policy == RestorePolicy.APPEND) before.queue + restored else listOf(restored) + before.queue,after.queue)
            assertTrue(day().occurrences.none { it.taskId == task.id })
        }
    }

    @Test fun holdingOriginalKeysSurvivesRestartMidnightReopenAndSeriesScopeEdits() = runBlocking {
        val first = monday.toEpochDay(); val p = SchedulePattern.Series(listOf(SeriesSegment(first,10*60,campusZone.id,30)))
        store.apply(TaskAdd(TaskInput("Repeat",ref="t")),SetSchedule("@t",p),FramePush("Held",listOf("@t")))
        val frame = store.state().frames.single(); val id = frame.items.single().taskId
        fun key(offset: Int) = OccurrenceKey.Schedule(id,first+offset)
        suspend fun view(n: Int) = store.api.observe(PlannerQuery.Occurrence(key(n),campusZone)).first() as OccurrenceView
        val at = monday.plusDays(4).atTime(23,58).atZone(campusZone).toInstant().toEpochMilli(); val moved = ExactInterval(at,at+234_567)
        store.apply(SetOccurrenceOverride(key(0),EditScope.THIS,OccurrenceEdit.MoveThis(moved)))
        val original = view(0).occurrence!!; val revision = day().revision
        store.apply(ReturnScheduledTaskToTray(key(3),revision),ReturnScheduledTaskToTray(key(0),revision))
        store.reopen()
        val held = day(monday.plusWeeks(1)).pendingOccurrences
        assertEquals(listOf(key(0),key(3)),held.map { it.key }); assertTrue(held.all { it.owner == Owner.FRAME && !it.completed })
        assertEquals(moved,held.first().previous); assertEquals(held.first(),view(0).pending); assertNull(view(0).occurrence)
        assertTrue(day(monday.plusDays(4)).occurrences.none { it.key == key(0) })
        val next = store.api.observe(PlannerQuery.Upcoming(at-1,campusZone,limit=6)).first() as UpcomingPage
        assertTrue(next.occurrences.none { it.key == key(0) || it.key == key(3) })
        for (scope in listOf(EditScope.ALL,EditScope.FOLLOWING)) assertTrue(store.api.preview(listOf(SetOccurrenceOverride(key(0),scope))) is PreviewResult.Rejected)
        store.apply(SetOccurrenceCompletion(key(0),true)); assertTrue(view(0).pending!!.completed); assertEquals(listOf(key(3)),day().pendingOccurrences.map { it.key })
        store.apply(SetOccurrenceCompletion(key(0),false),TaskFinish(id)); assertTrue(day().pendingOccurrences.isEmpty())
        store.apply(TaskReopen(id,day().revision))
        val restored = day().pendingOccurrences
        assertEquals(held.map { it.key to it.previous },restored.map { it.key to it.previous }); assertTrue(restored.all { !it.completed && it.owner == Owner.FRAME })
        store.apply(SetOccurrenceOverride(key(1),EditScope.ALL)); assertTrue(day().pendingOccurrences.isEmpty())
        store.apply(SetSchedule(id,p)); assertEquals(held.map { it.key },day().pendingOccurrences.map { it.key })
        store.apply(SetOccurrenceOverride(key(2),EditScope.FOLLOWING)); assertEquals(listOf(key(0)),day().pendingOccurrences.map { it.key })
        assertNull(view(3).occurrence); assertNull(view(3).pending)
        store.apply(SetOccurrenceOverride(key(0),EditScope.THIS,OccurrenceEdit.MoveThis(moved)))
        val back = view(0).occurrence!!; assertEquals(original.key,back.key); assertEquals(original.startMillis,back.startMillis); assertEquals(original.endMillis,back.endMillis)
        assertTrue(back.version > held.first().version); assertEquals(Owner.FRAME,back.owner)
        store.apply(ReturnScheduledTaskToTray(key(0),day().revision),SetOccurrenceOverride(key(0),EditScope.THIS)); assertNull(view(0).pending); assertNull(view(0).occurrence)
        store.apply(ReturnScheduledTaskToTray(key(1),day().revision),SetSchedule(id,null)); assertTrue(day().pendingOccurrences.isEmpty()); assertNull(view(1).pending)
        assertEquals(id,store.state().frames.single().items.single().current!!.id)
    }

    private fun role(kind: RoutineKind, minute: Int) = SetSchedule(kind.scheduleId,
        SchedulePattern.Series(listOf(SeriesSegment(LocalDate.of(1,1,1).toEpochDay(),minute,null,0))))
    @Test fun courseAndWakeAtSameTimeCheckOffIndependentlyAndTheNextWeekRemainsOpen() = runBlocking {
        val term = TermSpec("Autumn", monday, 2, BellSchedule.SUMMER)
        val meetings = listOf(1, 2).map { term.meeting(it, 1, "Seminar", "A", 1, 2) }
        val start = meetings.first().startMillis
        val local = Instant.ofEpochMilli(start).atZone(campusZone)
        val draft = store.api.stageCourseImport(term, meetings)
        store.apply(CourseImport(draft),role(RoutineKind.WAKE,local.hour * 60 + local.minute))
        val trigger = start - 900_000L
        assertEquals(setOf("Seminar",RoutineKind.WAKE.label()),store.db.nextReminderGroup(trigger,campusZone).map { it.occurrence.title }.toSet())
        val first = OccurrenceKey.Course(CourseOccurrenceId.of(term.id,HUST_SOURCE,meetings.first()))
        store.apply(SetOccurrenceCompletion(first,true,day().revision))
        assertEquals(RoutineKind.WAKE.label(),store.db.nextReminderGroup(trigger,campusZone).single().occurrence.title)
        val wake = OccurrenceKey.Schedule(RoutineKind.WAKE.scheduleId,monday.toEpochDay())
        store.apply(SetOccurrenceCompletion(wake,true,day().revision),CourseImport(draft))
        store.reopen(); assertEquals(setOf(first,wake),day().occurrences.filter { it.completed }.map { it.key }.toSet())
        val tomorrow = day(monday.plusDays(1)); assertFalse(tomorrow.occurrences.single().completed)
        assertEquals(tomorrow.occurrences.single().key,store.db.nextReminderGroup(trigger,campusZone).single().occurrence.key)
        assertTrue(day(monday.plusWeeks(1)).occurrences.none { it.completed })
        store.apply(TermRemove(term.id,HUST_SOURCE))
        assertTrue(day().occurrences.none { it.course != null })
        store.apply(CourseImport(store.api.stageCourseImport(term,meetings)))
        assertFalse(day().occurrences.single { it.key == first }.completed)
        store.apply(SetSchedule(RoutineKind.WAKE.scheduleId,null))
        assertTrue(day().occurrences.none { it.role != null })
    }

    @Test fun wallClockRoutinesFollowTheDayAcrossGapsFoldsAndSkippedDates() = runBlocking {
        val ny = ZoneId.of("America/New_York"); val spring = LocalDate.of(2026, 3, 8); val fold = LocalDate.of(2026, 11, 1)
        store.apply(role(RoutineKind.WAKE,150),role(RoutineKind.SLEEP,90))
        assertEquals(spring.atTime(3,30).atZone(ny).toInstant().toEpochMilli(),day(spring,ny).occurrences.single { it.role == RoutineKind.WAKE }.startMillis)
        assertEquals(fold.atTime(1,30).atOffset(ZoneOffset.ofHours(-4)).toInstant().toEpochMilli(),day(fold,ny).occurrences.single { it.role == RoutineKind.SLEEP }.startMillis)
        assertTrue(day(LocalDate.of(2011,12,30),ZoneId.of("Pacific/Apia")).occurrences.isEmpty())
        val query = day(spring, ny).day
        store.apply(TaskAdd(TaskInput("At bedtime",ref = "task")),exact("@task",spring.atTime(1,30).atZone(ny).toOffsetDateTime(),5))
        assertEquals(1,day(spring,ny).occurrences.count { it.taskId != null }); assertEquals(2,day(spring,ny).occurrences.count { it.role != null })
        assertEquals(2, store.db.nextReminderGroup(query.startMillis, ny).size)
    }

    @Test fun firstPlacementChecksMaskKeepsPointAndCreatesOnlyRealReminder() = runBlocking {
        val reminder=ReminderRule("five",ReminderWhen.BeforeStart(300_000L))
        val rule=RepeatRule(RepeatUnit.WEEKLY,2,9,end=RepeatEnd.Count(3))
        val defaults=TaskScheduleDefaults(rule,listOf(reminder)); store.apply(TaskAdd(TaskInput("Review",minutes=0,scheduleDefaults=defaults)))
        store.reopen(); val item=day().tray.single(); val id=item.id; val revision=day().revision
        assertEquals(defaults,item.scheduleDefaults); assertNull(item.schedule); assertTrue(day().occurrences.isEmpty())
        val at=monday.atTime(10,0).atZone(campusZone).toInstant().toEpochMilli(); assertTrue(store.db.nextReminderGroup(at-300_000,campusZone).isEmpty())
        val place=PlaceTask(id,at+15_000,campusZone.id,expectedRevision=revision)
        assertTrue(store.api.preview(listOf(place.copy(startMillis=at+86_400_000))) is PreviewResult.Rejected)
        assertTrue(store.api.preview(listOf(place.copy(expectedRevision=revision-1))) is PreviewResult.Rejected); assertEquals(revision,day().revision)
        val preview=store.proposal(place); val actual=preview.changes.mapNotNull { it.after as? SeriesSnapshot }.single()
        assertEquals(place.startMillis,actual.requestedStartMillis); assertEquals(ExactInterval(at,at),actual.first)
        assertEquals(listOf(reminder),preview.changes.mapNotNull { it.after as? ReminderSnapshot }.single().effective)
        assertTrue(store.api.commit(preview.proposalId) is CommitResult.Applied); store.reopen()
        val event=day().occurrences.single(); assertEquals(OccurrenceKey.Schedule(id,monday.toEpochDay()),event.key); assertTrue(event.point)
        assertEquals(event.key,store.db.nextReminderGroup(at-300_000,campusZone).single().occurrence.key)
        store.apply(SetOccurrenceOverride(OccurrenceKey.Schedule(id,monday.toEpochDay()+3),EditScope.FOLLOWING,OccurrenceEdit.Retime(16*60,campusZone.id,10,1)))
        val moved=day(monday.plusDays(15)).occurrences.single(); assertEquals(OccurrenceKey.Schedule(id,monday.toEpochDay()+14),moved.key)
        assertTrue(day(monday.plusDays(18)).occurrences.isEmpty())
    }

    @Test fun upcomingIncludesCarryInAndFindsDistantDatesWithStableTiesBothWays() = runBlocking {
        val pivot=monday.atStartOfDay(campusZone).toInstant().toEpochMilli()
        store.apply(*buildList {
            add(TaskAdd(TaskInput("Overnight",ref="night"))); add(SetSchedule("@night",SchedulePattern.Once(ExactInterval(pivot-60_000,pivot+120_000))))
            for (i in 0..20) { add(TaskAdd(TaskInput("Tie $i",ref="t$i"))); add(SetSchedule("@t$i",SchedulePattern.Once(ExactInterval(pivot,pivot)))) }
            add(TaskAdd(TaskInput("Distant",ref="far"))); add(SetSchedule("@far",SchedulePattern.Series(listOf(SeriesSegment(monday.plusMonths(5).toEpochDay(),540,campusZone.id,0,rule=RepeatRule(RepeatUnit.YEARLY))))))
        }.toTypedArray())
        val query=PlannerQuery.Upcoming(pivot,campusZone,limit=20)
        suspend fun page(q: PlannerQuery.Upcoming)=store.api.observe(q).first() as UpcomingPage
        val a=page(query); assertFalse(a.hasPrevious); assertTrue(a.hasNext); assertEquals("Overnight",a.occurrences.first().title)
        assertEquals(pivot+1,a.nextRefreshMillis); val cursor=a.occurrences.last().cursor(a.revision)
        val b=page(query.copy(cursor=cursor,limit=3)); assertEquals(3,b.occurrences.size); assertTrue(b.hasPrevious); assertTrue(b.hasNext)
        assertEquals("Distant",b.occurrences.last().title); val ties=(a.occurrences+b.occurrences).filter { it.title.startsWith("Tie ") }.map { it.stableKey }
        assertEquals(21,ties.size); assertEquals(ties.toSortedSet().toList(),ties)
        assertEquals(a.occurrences,page(query.copy(cursor=b.occurrences.first().cursor(a.revision),direction=PageDirection.BACKWARD)).occurrences)
        store.apply(TaskAdd(TaskInput("Unscheduled"))); assertEquals(a.occurrences,page(query.copy(cursor=cursor)).occurrences)
        store.reopen(); val next=page(query.copy(asOfMillis=pivot+120_000,limit=1)); assertEquals("Distant",next.occurrences.single().title)
        assertEquals(next.occurrences.single().startMillis,next.nextRefreshMillis)
    }

    @Test fun movedPointRetainsOriginalKeyAcrossFutureAndWholeSeriesEditsAndPrivateFrameSnapshot() = runBlocking {
        val start = monday.toEpochDay()
        val first = SeriesSegment(start,23*60+59,campusZone.id,0)
        val initial = SchedulePattern.Series(listOf(first))
        store.apply(TaskAdd(TaskInput("Daily","saved note",0,"d")),SetSchedule("@d",initial))
        val id = store.state().queue.single().id
        fun key(n: Int) = OccurrenceKey.Schedule(id,start+n)
        val moved = monday.plusDays(2).atStartOfDay(campusZone).toInstant().toEpochMilli()
        store.apply(SetOccurrenceOverride(key(1),EditScope.THIS,OccurrenceEdit.MoveThis(ExactInterval(moved,moved))),SetOccurrenceCompletion(key(1),true),
            FramePush("saved cycle",listOf(id)))
        val frame = store.state().frames.single()
        store.apply(SetOccurrenceOverride(key(2),EditScope.FOLLOWING,OccurrenceEdit.Retime(8*60,first.zone,60)),
            TaskEdit(id,notes = "new note"))
        assertTrue(day(monday.plusDays(1)).occurrences.isEmpty())
        val same = day(monday.plusDays(2)).occurrences
        assertEquals(listOf(key(1),key(2)),same.map { it.key }); assertTrue(same.first().point && same.first().completed)
        assertEquals(60*60_000L,same.last().endMillis-same.last().startMillis); assertFalse(same.last().completed)
        val changed = store.proposal(SetOccurrenceOverride(key(2),EditScope.ALL,OccurrenceEdit.Retime(0,first.zone,first.minutes)))
        assertEquals(1,(changed.changes.single().after as SeriesSnapshot).explicitExceptions)
        assertTrue(store.api.commit(changed.proposalId) is CommitResult.Applied); store.reopen()
        assertEquals(listOf(key(1),key(2)),day(monday.plusDays(2)).occurrences.map { it.key })
        assertEquals(frame.items.single().schedule,store.state().frames.single().items.single().schedule)
        assertEquals("saved note",store.state().frames.single().items.single().notes)
        assertEquals("new note",store.state().frames.single().items.single().current!!.notes)
        assertEquals(key(80_000),day(monday.plusDays(80_000)).occurrences.single().key)
    }
}
