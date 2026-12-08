package io.github.nakanomk.stacklife.acceptance

import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.nakanomk.stacklife.courses.*
import io.github.nakanomk.stacklife.planner.*
import io.github.nakanomk.stacklife.planner.PlannerCommand.*
import io.github.nakanomk.stacklife.storage.RoomPlannerApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.*

@RunWith(AndroidJUnit4::class)
class EnergyTransactionTest {
    @get:Rule val store = WorkspaceFixture()
    private val ny = ZoneId.of("America/New_York")
    private val date = LocalDate.of(2026,12,7)
    private var zone: ZoneId = ny
    private var now: Instant = date.atTime(10,30).atZone(ny).toInstant()
    private val api by lazy { RoomPlannerApi(store.db, clock = { Clock.fixed(now,zone) }, elapsed = { 1_000L }) }
    private suspend fun rev() = store.state().revision
    private suspend fun preview(vararg commands: PlannerCommand): PreviewResult.Ready {
        val p = api.preview(commands.toList()); assertTrue(p.toString(), p is PreviewResult.Ready); return p as PreviewResult.Ready
    }
    private suspend fun apply(vararg commands: PlannerCommand): CommitResult.Applied {
        val result = api.commit(preview(*commands).proposalId)
        assertTrue(result.toString(),result is CommitResult.Applied); return result as CommitResult.Applied
    }
    private suspend fun day(d: LocalDate = date, z: ZoneId = ny) = api.observe(PlannerQuery.EnergyDay(d,z)).first() as EnergyDayView
    private suspend fun event(s: EnergySubject) = api.observe(PlannerQuery.EventEnergy(s)).first() as EventEnergyView
    private suspend fun row(s: EnergySubject) = store.db.withTransaction { store.db.energyDao().observation(s.storageKey()) }
    private suspend fun enable() = apply(SetEnergySettings(EnergySettings(true,12.0),rev()))
    private fun at(d: LocalDate, h: Int, m: Int) = d.atTime(h,m).atZone(ny).toInstant().toEpochMilli()

    @Test fun onlySuccessfulExplicitTransitionsFreezeAnObservationAtCommitTime() = runBlocking {
        val base = rev(); val s = EnergySubject.Task(apply(TaskAdd(TaskInput("Before", minutes=75,ref="t")),
            SetSchedule("@t",SchedulePattern.Once(ExactInterval(at(date,8,0),at(date,8,15)))),
            SetEnergySettings(EnergySettings(enabled=true),base),SetEventEffort(EnergySubject.Task("@t"),EffortLevel.NORMAL,base)).refs.getValue("t"))
        val key = OccurrenceKey.Schedule(s.taskId)
        val stale = preview(TaskFinish(s.taskId)); apply(TaskEdit(s.taskId,notes="new note"))
        assertEquals(CommitFailure.STALE_PREVIEW,(api.commit(stale.proposalId) as CommitResult.Rejected).code); assertNull(row(s))
        apply(SetOccurrenceCompletion(key,true),SetOccurrenceCompletion(key,false)); assertNull(row(s))
        val p = preview(SetOccurrenceCompletion(key,true)); assertNull(row(s))
        now = date.plusDays(1).atTime(0,1).atZone(ny).toInstant()
        assertTrue(api.commit(p.proposalId) is CommitResult.Applied)
        val fact = requireNotNull(row(s)); assertEquals(now.toEpochMilli(),fact.completedAtMillis); assertNull(fact.actualMinutes)
        assertEquals(900_000L,fact.plannedMillis!!); assertEquals(EffortLevel.NORMAL,fact.plannedEffort)
        assertEquals(date.plusDays(1).toEpochDay(),fact.recordedDay); assertEquals(ny.id,fact.zoneId)
        now = now.plusSeconds(150); zone = ZoneId.of("Pacific/Honolulu")
        apply(SetOccurrenceCompletion(key,true),TaskEdit(s.taskId,title="After", minutes=1),SetEventEffort(s,EffortLevel.HEAVY,rev()))
        assertEquals(fact,row(s)); assertEquals(0.0,day(date,zone).recordedLoad,0.0)
        assertEquals(1.0,day(date.plusDays(1),zone).recordedLoad,0.0)
        apply(TaskReopen(s.taskId,rev())); assertNull(event(s).activeObservation); assertEquals(now.toEpochMilli(),row(s)!!.cancelledAtMillis!!)
        now = now.plusSeconds(5); apply(TaskFinish(s.taskId))
        assertEquals(now.toEpochMilli(),row(s)!!.completedAtMillis); assertEquals(date.toEpochDay(),row(s)!!.recordedDay)
        assertEquals(1.5,day(date,zone).recordedLoad,0.0); assertEquals(0.0,day(date.plusDays(1),zone).recordedLoad,0.0)
    }

    @Test fun undoRestoresPreviousObservationAndRejectsAnAlteredBatchAfterImage() = runBlocking {
        enable(); val ids = apply(TaskAdd(TaskInput("A",ref="a")),TaskAdd(TaskInput("B",ref="b"))).refs
        val a = EnergySubject.Task(ids.getValue("a")); val b = EnergySubject.Task(ids.getValue("b")); val pair = listOf(a.taskId,b.taskId)
        apply(TaskFinish(a.taskId)); now = now.plusSeconds(4); apply(TaskReopen(a.taskId,rev()))
        val inactive = row(a); assertNotNull(inactive!!.cancelledAtMillis)
        now = now.plusSeconds(4); val first = apply(QueueFinishSelection(pair,rev()))
        apply(TaskEdit(a.taskId,notes="Keep this later note")); assertTrue(api.applyWorkspaceReceipt(first.requestId,WorkspaceReceiptAction.UNDO) is CommitResult.Applied)
        assertEquals(inactive,row(a)); assertNull(row(b)); assertEquals("Keep this later note",store.state().queue.first().notes)
        val second = apply(QueueFinishSelection(pair,rev())); val bBefore = row(b)
        val correction = event(a).activeObservation!!.copy(actualMinutes=5,feltEffort=EffortLevel.HEAVY)
        apply(SetEnergyFeedback(a,correction,rev())); val revision = rev()
        assertTrue(api.applyWorkspaceReceipt(second.requestId,WorkspaceReceiptAction.UNDO) is CommitResult.Rejected)
        assertEquals(revision,rev()); assertTrue(store.state().queue.isEmpty()); assertEquals(correction,event(a).activeObservation); assertEquals(bBefore,row(b))
        store.reopen(); assertTrue(store.api.applyWorkspaceReceipt(second.requestId,WorkspaceReceiptAction.UNDO) is CommitResult.Rejected)
        val persisted = store.api.observe(PlannerQuery.EventEnergy(a)).first() as EventEnergyView
        assertEquals(correction,persisted.activeObservation)
    }

    @Test fun pendingGraphCompletionAndParentTerminationNeverMultiplySeriesSamples() = runBlocking {
        enable(); val d = date.toEpochDay(); val r = rev()
        val setup = apply(TaskAdd(TaskInput("Repeat",ref="t")), SetSchedule("@t",SchedulePattern.Series(listOf(SeriesSegment(d,600,ny.id,20)))),
            SetEventEffort(EnergySubject.Task("@t"),EffortLevel.LIGHT,r),GraphCreate("Sources","g"),
            GraphPatch("@g",listOf(GraphEdit.LinkExisting(GraphLink.Occurrence("@t",d),ref="n"))))
        val id = setup.refs.getValue("t"); val parent = EnergySubject.Task(id); val k = OccurrenceKey.Schedule(id,d); val s = k.energySubject()
        val g = setup.refs.getValue("g"); val n = setup.refs.getValue("n")
        apply(ReturnScheduledTaskToTray(k,rev())); assertEquals(EffortLevel.LIGHT,event(s).inherited)
        assertTrue(day().planned.isEmpty()); assertTrue(day().recorded.isEmpty())
        apply(GraphPatch(g,listOf(GraphEdit.SetLinkedCompletion(n,true))))
        assertEquals(listOf(s),day().recorded.map { it.subject }); assertEquals(2.0/3.0,day().recordedLoad,1e-9)
        val frozen = row(s); apply(TaskFinish(id)); assertNull(row(parent)); assertEquals(frozen,row(s))
        apply(TaskReopen(id,rev())); assertEquals(frozen,row(s)); assertTrue((api.observe(PlannerQuery.Occurrence(k,ny)).first() as OccurrenceView).pending!!.completed)
        apply(GraphPatch(g,listOf(GraphEdit.SetLinkedCompletion(n,false))))
        assertTrue(day().recorded.isEmpty()); assertNull(event(s).activeObservation)
        apply(SetOccurrenceCompletion(k,true)); assertEquals(listOf(s),day().recorded.map { it.subject })
    }

    @Test fun pauseDoesNotBackfillAndClearingLearningKeepsSettingsAndManualValues() = runBlocking {
        val ids = apply(TaskAdd(TaskInput("Legacy",ref="old")),TaskFinish("@old"),TaskAdd(TaskInput("Recorded",ref="t")),TaskAdd(TaskInput("Paused",ref="off"))).refs
        val old = EnergySubject.Task(ids.getValue("old")); val t = EnergySubject.Task(ids.getValue("t")); val off = EnergySubject.Task(ids.getValue("off"))
        enable(); assertNull(row(old)); val r = rev(); apply(SetEventEffort(t,EffortLevel.NORMAL,r),SetDailyEnergy(date.toEpochDay(),ny.id,DailyEnergyReview(4),r),TaskFinish(t.taskId))
        val frozen = row(t); apply(SetEnergySettings(EnergySettings(false,12.0),rev()),TaskFinish(off.taskId)); assertNull(row(off)); assertEquals(frozen,row(t))
        enable(); assertNull(row(off)); assertNull(row(old)); assertEquals(DailyEnergyReview(4),day().review)
        assertTrue(api.preview(listOf(SetEnergyFeedback(old,EnergyFeedback(date.toEpochDay(),ny.id,10),rev()))) is PreviewResult.Rejected)
        apply(ClearEnergyLearning(rev())); val cleared = day(); assertEquals(EnergySettings(true,12.0),cleared.settings)
        assertNull(cleared.review); assertTrue(cleared.recorded.isEmpty()); assertEquals(0,cleared.capacity.samples)
        assertEquals(EffortLevel.NORMAL,event(t).manual); assertNull(row(t)); assertNull(event(t).activeObservation)
    }

    @Test fun civilDayIntersectionAndCorrectionsUseBothLocalMidnights() = runBlocking {
        val spring = LocalDate.of(2026,3,8); val fall = LocalDate.of(2026,11,1); val r = rev()
        val setup = apply(TaskAdd(TaskInput("Across spring",ref="t")),SetSchedule("@t",SchedulePattern.Once(ExactInterval(at(spring.minusDays(1),23,30),at(spring,3,30)))),
            SetEnergySettings(EnergySettings(enabled=true),r),SetEventEffort(EnergySubject.Task("@t"),EffortLevel.LIGHT,r),
            TaskAdd(TaskInput("Unrated point",ref="p")),SetSchedule("@p",SchedulePattern.Once(ExactInterval(at(spring,1,0),at(spring,1,0)))))
        val t = EnergySubject.Task(setup.refs.getValue("t")); val point = EnergySubject.Task(setup.refs.getValue("p"))
        val history = api.observe(PlannerQuery.EnergyHistory(spring.minusDays(1),spring,ny)).first() as EnergyHistoryView
        assertEquals(listOf(1.0,5.0),history.days.map { it.plannedLoad }); assertEquals(listOf(0,1),history.days.map { it.unrated })
        apply(TaskFinish(point.taskId)); assertNull(day().recorded.single().minutes); assertNull(day().coverage)
        apply(SetEnergyFeedback(point,EnergyFeedback(date.toEpochDay(),ny.id,actualMinutes=0),rev())); assertEquals(0.0,day().recorded.single().minutes!!,0.0)
        apply(TaskFinish(t.taskId)); val recorded = event(t).activeObservation!!
        for ((d,max) in listOf(spring to 1380,fall to 1500)) {
            val f = recorded.copy(recordedDay=d.toEpochDay(),actualMinutes=max,feltEffort=EffortLevel.NORMAL)
            apply(SetEnergyFeedback(t,f,rev())); val expected = max / 30.0 * 2
            assertEquals(expected,day(d).recordedLoad,0.0); assertEquals(1.0,day(d).coverage!!,0.0)
            assertTrue(api.preview(listOf(SetEnergyFeedback(t,f.copy(actualMinutes=max+1),rev()))) is PreviewResult.Rejected); assertEquals(f,event(t).activeObservation)
        }
        val current = event(t).activeObservation; assertTrue(api.preview(listOf(SetEnergyFeedback(t,recorded.copy(recordedDay=date.plusDays(1).toEpochDay()),rev()))) is PreviewResult.Rejected)
        assertEquals(current,event(t).activeObservation)
    }

    private val term = TermSpec("Energy course", LocalDate.of(2026,9,7),2,BellSchedule.SUMMER)
    private val original = ManualSeries(CoursePattern("Lab","A",1,1,2),setOf(1))
    private val replacement = ManualSeries(CoursePattern("Seminar","B",2,3,5),setOf(1))
    private suspend fun course(title: String) = (api.observe(PlannerQuery.Week(term.id,1)).first() as CourseWeek).classes.single { it.meeting.title == title }
        .let { OccurrenceKey.Course(CourseOccurrenceId.of(it.termId,it.source,it.meeting)) }

    @Test fun observationInsertFailureRollsBackTheEntireBatchAndItsReceipt() = runBlocking {
        enable(); val ids = apply(TaskAdd(TaskInput("A",ref="a")),TaskAdd(TaskInput("B",ref="b"))).refs
        val a = EnergySubject.Task(ids.getValue("a")); val b = EnergySubject.Task(ids.getValue("b"))
        val before = store.state(); val preview = preview(QueueFinishSelection(listOf(a.taskId,b.taskId),before.revision))
        val sql = store.db.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER reject_second_energy BEFORE INSERT ON energy_observations WHEN (SELECT count(*) FROM energy_observations)>0 BEGIN SELECT RAISE(ABORT,'blocked'); END")
        try { assertEquals(CommitFailure.STORAGE,(api.commit(preview.proposalId) as CommitResult.Rejected).code) }
        finally { sql.execSQL("DROP TRIGGER reject_second_energy") }
        assertEquals(before,store.state()); assertNull(row(a)); assertNull(row(b))
        assertTrue(api.applyWorkspaceReceipt(preview.proposalId,WorkspaceReceiptAction.UNDO) is CommitResult.Rejected)
        apply(QueueFinishSelection(listOf(a.taskId,b.taskId),before.revision))
        assertEquals(setOf(a,b),day().recorded.map { it.subject }.toSet())
    }

    @Test fun importReplayAndUnannotatedRoutineCompletionNeverInventWork() = runBlocking {
        enable(); val meeting = term.meeting(1,1,"Course","A",1,2)
        fun stage() = CourseImport(api.stageCourseImport(term,listOf(meeting)))
        val key = OccurrenceKey.Course(CourseOccurrenceId.of(term.id,HUST_SOURCE,meeting))
        val wake = OccurrenceKey.Schedule(RoutineKind.WAKE.scheduleId,date.toEpochDay())
        apply(stage(),SetSchedule(wake.scheduleId,SchedulePattern.Series(listOf(SeriesSegment(date.toEpochDay(),7*60,null,0)))))
        apply(SetOccurrenceCompletion(wake,true),SetOccurrenceCompletion(key,true))
        val old = requireNotNull(row(key.energySubject())); assertNull(row(wake.energySubject()))
        assertTrue(day().planned.none { it.subject == wake.energySubject() })
        now = now.plusSeconds(1800); apply(stage()); assertEquals(old,row(key.energySubject()))
        apply(TermRemove(term.id,HUST_SOURCE)); assertEquals(old,row(key.energySubject()))
        apply(stage()); assertEquals(old,row(key.energySubject())); assertFalse((api.observe(PlannerQuery.Occurrence(key,campusZone)).first() as OccurrenceView).occurrence!!.completed)
        assertEquals(listOf(key.energySubject()),day().recorded.map { it.subject })
    }

    @Test fun inheritedVotesDoNotMultiplyAndPastDayCorrectionsRecomputeCapacityAndSuggestions() = runBlocking {
        val first = date.minusDays(7); val base = rev()
        val id = apply(SetEnergySettings(EnergySettings(enabled=true),base),TaskAdd(TaskInput("Read",ref="t")),
            SetSchedule("@t",SchedulePattern.Series(listOf(SeriesSegment(first.toEpochDay(),600,ny.id,60)))),
            SetEventEffort(EnergySubject.Task("@t"),EffortLevel.LIGHT,base)).refs.getValue("t")
        val parent = EnergySubject.Task(id)
        fun key(d: LocalDate) = OccurrenceKey.Schedule(id,d.toEpochDay())
        for (i in 0L..6L) {
            val d = first.plusDays(i); now = d.atTime(18,0).atZone(ny).toInstant()
            apply(SetOccurrenceCompletion(key(d),true),SetDailyEnergy(d.toEpochDay(),ny.id,DailyEnergyReview(3),rev()))
        }
        now = date.atTime(8,0).atZone(ny).toInstant()
        apply(SetEventEffort(parent,null,rev()))
        val target = key(date).energySubject(); val inherited = event(target)
        assertNull(inherited.suggested); assertEquals(1,inherited.suggestionSamples)
        assertEquals(EnergyCapacity(7,2.0,2.0,2.0),day().capacity)
        assertEquals(EnergyCapacity(6),day(date.minusDays(1)).capacity)
        for (i in 4L..6L) {
            val s = key(first.plusDays(i)).energySubject()
            apply(SetEnergyFeedback(s,event(s).activeObservation!!.copy(feltEffort=EffortLevel.HEAVY),rev()))
        }
        val suggested = event(target); assertEquals(EffortLevel.HEAVY,suggested.suggested); assertEquals(4,suggested.suggestionSamples); assertNull(suggested.manual)
        val yesterday = date.minusDays(1)
        apply(SetDailyEnergy(yesterday.toEpochDay(),ny.id,DailyEnergyReview(3,excludeFromLearning=true),rev()))
        assertEquals(EnergyCapacity(6),day().capacity); assertEquals(6.0,day(yesterday).recordedLoad,0.0)
        apply(ClearEnergyLearning(rev())); assertNull(event(target).suggested); assertEquals(0,event(target).suggestionSamples); assertEquals(EnergyCapacity(0),day().capacity)
    }

    @Test fun manualCourseCorrespondenceRekeysOneFactAndReopeningInvalidatesIt() = runBlocking {
        enable(); apply(ManualCourse(term.id,null,original,term)); val k = course(original.pattern.title); val s = k.energySubject()
        apply(SetEventEffort(s,EffortLevel.HEAVY,rev()),SetOccurrenceCompletion(k,true)); val feedback = EnergyFeedback(date.minusDays(1).toEpochDay(),ny.id,16,EffortLevel.NORMAL)
        apply(SetEnergyFeedback(s,feedback,rev())); val initial = requireNotNull(row(s)); now = now.plusSeconds(3600)
        apply(ManualCourse(term.id,original,replacement)); val changed = course(replacement.pattern.title); val target = changed.energySubject()
        assertNotEquals(k,changed); assertNull(row(s)); assertNull(event(s).manual); assertEquals(EffortLevel.HEAVY,event(target).manual)
        val rekeyed = requireNotNull(row(target))
        assertEquals(initial.copy(subject=target.storageKey(),revision=rekeyed.revision),rekeyed); assertEquals(feedback,event(target).activeObservation)
        assertEquals(listOf(target), day(date.minusDays(1)).recorded.map { it.subject }); assertTrue((api.observe(PlannerQuery.Occurrence(changed,campusZone)).first() as OccurrenceView).occurrence!!.completed)
        apply(SetOccurrenceCompletion(changed,false)); assertTrue(day(date.minusDays(1)).recorded.isEmpty()); assertEquals(now.toEpochMilli(),row(target)!!.cancelledAtMillis!!)
    }

    @Test fun replacingACourseWithAnOccupiedHistoricalIdentityRejectsTheEntireBatch() = runBlocking {
        enable(); apply(ManualCourse(term.id,null,original,term),ManualCourse(term.id,null,replacement))
        val old = course(original.pattern.title); val other = course(replacement.pattern.title)
        apply(SetOccurrenceCompletion(other,true)); now = now.plusSeconds(500); apply(SetOccurrenceCompletion(old,true),ManualCourse(term.id,replacement,null))
        val existing = day().recorded; assertEquals(setOf(old.energySubject(),other.energySubject()),existing.map { it.subject }.toSet())
        val initial = store.state(); val src = row(old.energySubject()); val dst = row(other.energySubject())
        assertTrue(api.preview(listOf(TaskAdd(TaskInput("Never")),ManualCourse(term.id,original,replacement))) is PreviewResult.Rejected)
        assertEquals(initial,store.state()); assertEquals(old,course(original.pattern.title)); assertEquals(src,row(old.energySubject())); assertEquals(dst,row(other.energySubject()))
    }
}
