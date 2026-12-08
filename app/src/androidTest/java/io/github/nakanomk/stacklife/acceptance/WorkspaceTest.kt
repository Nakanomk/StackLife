package io.github.nakanomk.stacklife.acceptance

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.nakanomk.stacklife.planner.*
import io.github.nakanomk.stacklife.planner.PlannerCommand.*
import io.github.nakanomk.stacklife.storage.PlannerDatabase
import io.github.nakanomk.stacklife.storage.RoomPlannerApi
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/** File-backed and private to one test; never clear or seed the installed app's database. */
class WorkspaceFixture : ExternalResource() {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "workspace-test-${UUID.randomUUID()}.db"
    lateinit var db: PlannerDatabase
        private set
    lateinit var api: PlannerApi
        private set

    override fun before() = reopen()
    fun reopen() {
        if (::db.isInitialized) db.close()
        db = PlannerDatabase.open(context, name)
        api = RoomPlannerApi(db)
    }
    override fun after() {
        db.close()
        context.deleteDatabase(name)
    }
    suspend fun state() = api.observe(PlannerQuery.Workspace).first() as Workspace
    suspend fun proposal(vararg commands: PlannerCommand): PreviewResult.Ready =
        when (val preview = api.preview(commands.toList())) {
            is PreviewResult.Ready -> preview
            is PreviewResult.Rejected -> throw AssertionError(preview.message)
        }
    suspend fun apply(vararg commands: PlannerCommand) {
        val result = api.commit(proposal(*commands).proposalId)
        assertTrue("Command failed: $result", result is CommitResult.Applied)
    }
}

internal fun exact(task: String, start: java.time.OffsetDateTime, minutes: Int, revision: Long? = null): SetSchedule {
    val from = start.toInstant().toEpochMilli()
    return SetSchedule(task, SchedulePattern.Once(ExactInterval(from,Math.addExact(from,minutes * 60_000L))),expectedRevision = revision)
}

@RunWith(AndroidJUnit4::class)
class WorkspaceTest {
    @get:Rule val store = WorkspaceFixture()

    @Test fun interruptionPreservesIdentityOrderAndHistoricalTextAcrossReopen() = runBlocking {
        store.apply(KeepRestoredFrames(true))
        store.apply(TaskAdd(TaskInput("A")), TaskAdd(TaskInput("B", "原备注", 45)), TaskAdd(TaskInput("C", ref = "c")), TaskFinish("@c"))
        val (a, b) = store.state().queue
        store.apply(FramePush("去开会", listOf(a.id, b.id)), TaskAdd(TaskInput("X")))
        val interrupted = store.state()
        val x = interrupted.queue.single()
        val frame = interrupted.frames.single()
        assertEquals("去开会", frame.reason)
        assertEquals(listOf(a.id, b.id), frame.items.map { it.taskId })
        store.apply(FrameRestore(frame.id, RestoreMode.SELECTED, listOf(b.id)))
        val partial = store.state()
        assertEquals(listOf(b.id, x.id), partial.queue.map { it.id })
        assertEquals(listOf(true, false), partial.frames.single().items.map { it.restorable })
        store.apply(FrameRestore(frame.id, RestoreMode.ALL))
        assertEquals(listOf(a.id, b.id, x.id), store.state().queue.map { it.id })
        store.apply(TaskEdit(b.id, "新标题", "新备注", 10), FramePush("再中断", listOf(b.id)))
        val expected = store.state()
        store.reopen()
        assertEquals(expected, store.state())
        val history = expected.frames.single { it.id == frame.id }
        assertEquals(0, history.remaining)
        assertEquals(listOf("A", "B"), history.items.map { it.title })
        assertEquals("原备注", history.items.last().notes)
        assertEquals(45, history.items.last().minutes)
        assertEquals("新标题", expected.frames.single { it.id != frame.id }.items.single().title)
        val staleEdit = TaskEdit(b.id, title = "旧编辑器", expectedFrameId = frame.id)
        assertTrue(store.api.preview(listOf(staleEdit)) is PreviewResult.Rejected)
        assertEquals(expected, store.state())
    }

    @Test fun optionalPushReasonAmendsOnlyTheCommittedFrameAcrossReopen() = runBlocking {
        store.apply(TaskAdd(TaskInput("A")), TaskAdd(TaskInput("B")), TaskAdd(TaskInput("C")))
        val (a, b, c) = store.state().queue
        val push = FramePush("  ", listOf(c.id, a.id), ref = "held")
        val preview = store.proposal(push)
        val id = preview.refs.getValue("held")
        val frameSnapshot = preview.changes.single { it.entityId == id }.after as FrameSnapshot
        assertEquals("", frameSnapshot.reason); assertEquals(FrameSource.PUSH, frameSnapshot.source)
        assertEquals(listOf(a.id, c.id), frameSnapshot.items.filter { it.restorable }.map { it.taskId })
        val applied = store.api.commit(preview.proposalId) as CommitResult.Applied
        assertEquals(preview.proposalId, applied.requestId)
        assertEquals(listOf(WorkspaceEffect.Pushed(id, listOf(a.id, c.id))), applied.effects)
        assertEquals(id, applied.refs.getValue("held"))
        assertTrue(store.api.commit(preview.proposalId) is CommitResult.Rejected)
        assertTrue(store.api.preview(listOf(push)) is PreviewResult.Rejected)
        val first = store.state().frames.single()
        assertEquals(id, first.id)
        assertEquals("", first.reason)
        assertEquals(listOf(a.id, c.id), first.items.map { it.taskId })

        store.apply(FramePush(taskIds = listOf(b.id)))
        store.reopen()
        val before = store.state()
        assertEquals(first, before.frames.last())
        assertTrue(store.api.preview(listOf(FrameAddReason(id, "  "))) is PreviewResult.Rejected)
        assertTrue(store.api.preview(listOf(FrameAddReason("不存在", "补充"))) is PreviewResult.Rejected)
        val reason = FrameAddReason(id, "  临时开会  ")
        val change = store.proposal(reason)
        assertEquals(before, store.state())
        assertTrue(store.api.commit(change.proposalId) is CommitResult.Applied)
        assertTrue(store.api.commit(change.proposalId) is CommitResult.Rejected)
        assertTrue(store.api.preview(listOf(FrameAddReason(id, "覆盖"))) is PreviewResult.Rejected)
        store.reopen()
        assertEquals(before.copy(revision = before.revision + 1,
            frames = listOf(before.frames.first(), first.copy(reason = "临时开会"))), store.state())
    }

    @Test fun prependKeepsCurrentQueueBehindSourceOrder() = checkRestore(RestorePolicy.PREPEND, listOf("A", "B", "X"))
    @Test fun appendKeepsCurrentQueueInFront() = checkRestore(RestorePolicy.APPEND, listOf("X", "A", "B"))
    @Test fun swapSavesCurrentQueueOnce() = checkRestore(RestorePolicy.SWAP, listOf("A", "B"))

    private fun checkRestore(policy: RestorePolicy, order: List<String>) = runBlocking {
        store.apply(SetRestorePolicy(policy), FrameCreate("计划", listOf(TaskInput("A"), TaskInput("B"))), TaskAdd(TaskInput("X")))
        val before = store.state()
        val frame = before.frames.single()
        val command = FrameRestore(frame.id, RestoreMode.ALL)
        val preview = store.proposal(command)
        assertEquals(before, store.state())
        assertEquals(before.revision, preview.baseRevision)
        val applied = store.api.commit(preview.proposalId) as CommitResult.Applied
        assertTrue(store.api.commit(preview.proposalId) is CommitResult.Rejected)
        val restored = store.state()
        assertEquals(order, restored.queue.map { it.title })
        val moved = applied.effects.single() as WorkspaceEffect.Restored
        assertEquals(frame.id, moved.frameId)
        assertEquals(frame.items.map { it.taskId }, moved.taskIds)
        assertEquals(policy, moved.policy)
        assertEquals(restored.revision, applied.revision)
        assertTrue(moved.sourceDeleted)
        assertFalse(restored.frames.any { it.id == frame.id })
        if (policy == RestorePolicy.SWAP) {
            val saved = restored.frames.single { it.source == FrameSource.SWAP }
            assertEquals(WorkspaceEffect.Pushed(saved.id, before.queue.map { it.id }), moved.swapped)
            assertEquals("切换栈帧前自动保存", saved.reason)
            assertEquals(before.queue.single().id, saved.items.single().taskId)
            assertTrue(saved.items.single().restorable)
        } else assertTrue(restored.frames.isEmpty())
        // A fresh tap on an already-empty frame must not save the current queue, even in SWAP.
        val empty = store.api.preview(listOf(command))
        if (empty is PreviewResult.Ready) store.api.commit(empty.proposalId)
        assertEquals(restored.frames, store.state().frames)
        assertEquals(restored.queue, store.state().queue)
        store.reopen()
        assertEquals(policy, store.state().restorePolicy)
        assertEquals(restored, store.state())
    }

    @Test fun partialSwapUsesSourceOrderAndDoesNotResurrectRemovedItems() = runBlocking {
        store.apply(SetRestorePolicy(RestorePolicy.SWAP), FrameCreate("计划", listOf(TaskInput("A"), TaskInput("B"), TaskInput("C"))), TaskAdd(TaskInput("X")))
        val frame = store.state().frames.single()
        val (a, b, c) = frame.items.map { it.taskId }
        val partial = store.proposal(FrameRestore(frame.id, RestoreMode.SELECTED, listOf(c, a)))
        val movement = (store.api.commit(partial.proposalId) as CommitResult.Applied).effects.single() as WorkspaceEffect.Restored
        assertEquals(RestorePolicy.PREPEND, movement.policy)
        assertNull(movement.swapped)
        assertEquals(listOf(a, c), movement.taskIds)
        assertEquals(listOf("A", "C", "X"), store.state().queue.map { it.title })
        assertEquals(listOf(b), store.state().frames.single().items.filter { it.restorable }.map { it.taskId })
        store.apply(TaskFinish(c), TaskRemove(a), FrameRestore(frame.id, RestoreMode.ALL))
        assertEquals(listOf(b), store.state().queue.map { it.id })
        assertEquals(listOf("X"), store.state().frames.single { it.source == FrameSource.SWAP }.items.map { it.title })
    }

    @Test fun partialPushFollowsQueueRatherThanCheckOrderAndValidatesWholeBatch() = runBlocking {
        store.apply(*(listOf("A", "B", "C", "D").map { TaskAdd(TaskInput(it)) }.toTypedArray()))
        val (a, b, c, d) = store.state().queue.map { it.id }
        store.apply(QueueOrder(listOf(d, b, c, a)))
        val before = store.state()
        val invalid = listOf(
            FrameCreate("  ", listOf(TaskInput("A"))), FramePush("停", emptyList()), FramePush("停", listOf(a, "missing")),
            QueueOrder(listOf(a, b, b, d)), TaskAdd(TaskInput(" ")), TaskEdit(a, "A", minutes = -1),
            FramePush("停", listOf("@not-declared")),
        )
        for (bad in invalid) {
            assertTrue(store.api.preview(listOf(bad)) is PreviewResult.Rejected)
            assertEquals(before, store.state())
        }
        val badBatch = listOf(TaskAdd(TaskInput("不应留下", ref = "p")), FramePush("停", listOf("@undeclared")))
        assertTrue(store.api.preview(badBatch) is PreviewResult.Rejected)
        assertEquals(before, store.state())
        store.apply(FramePush("停", listOf(a, d)))
        val after = store.state()
        assertEquals(listOf(b, c), after.queue.map { it.id })
        assertEquals(listOf(d, a), after.frames.single().items.map { it.taskId })
    }

    @Test fun batchAliasesResolveToOneTaskWithoutEditingItsSnapshot() = runBlocking {
        store.apply(
            FrameCreate("准备", listOf(TaskInput("原题", ref = "a"), TaskInput("另一项")), ref = "f"),
            FrameRestore("@f", RestoreMode.SELECTED, listOf("@a")),
            TaskEdit("@a", "新题"),
        )
        val state = store.state()
        val a = state.queue.single()
        val history = state.frames.single()
        assertEquals("新题", a.title)
        assertEquals(a.id, history.items.first().taskId)
        assertEquals("原题", history.items.first().title)
        assertEquals(listOf(false, true), history.items.map { it.restorable })
    }

    @Test fun removedEntitiesComeFromTheCommittedBatchInCommandOrder() = runBlocking {
        store.apply(TaskAdd(TaskInput("保留")), TaskAdd(TaskInput("移出")),
            FrameCreate("旧一", listOf(TaskInput("结束", ref = "a"))), TaskFinish("@a"),
            FrameCreate("旧二", listOf(TaskInput("结束", ref = "b"))), TaskFinish("@b"))
        val before = store.state()
        val removing = before.queue.last().id
        val history = before.frames.map { it.id }.reversed().toMutableList()
        val expected = history.toList()
        val ready = store.proposal(TaskRemove(removing), DeleteFrameHistory(history))
        history.clear()
        val receipt = store.api.commit(ready.proposalId) as CommitResult.Applied
        assertEquals(listOf(WorkspaceEffect.Removed(listOf(removing), null), WorkspaceEffect.DeletedHistory(expected)), receipt.effects)
        assertTrue(store.api.commit(ready.proposalId) is CommitResult.Rejected)
        store.reopen()
        val after = store.state()
        assertEquals(before.queue.take(1), after.queue)
        assertTrue(after.frames.isEmpty())
        assertEquals(after.revision, receipt.revision)
    }

    @Test fun proposalsAreLocalConsumableAndRejectOtherRevision() = runBlocking {
        val stale = store.proposal(TaskAdd(TaskInput("不应留下")))
        store.apply(TaskAdd(TaskInput("X")))
        val current = store.state()
        assertEquals(CommitFailure.STALE_PREVIEW, (store.api.commit(stale.proposalId) as CommitResult.Rejected).code)
        val cancelled = store.proposal(TaskRemove(current.queue.single().id))
        store.api.discard(cancelled.proposalId)
        assertTrue(store.api.commit(cancelled.proposalId) is CommitResult.Rejected)
        val abandoned = store.proposal(TaskAdd(TaskInput("未确认")))
        store.reopen()
        assertTrue(store.api.commit(abandoned.proposalId) is CommitResult.Rejected)
        assertEquals(current, store.state())
    }

    @Test fun frameDeletionPreservesHistoryAndUndoRestoresEverySchedule() = runBlocking {
        val zone = java.time.ZoneId.of("UTC")
        val day = java.time.LocalDate.of(2027, 4, 5).toEpochDay()
        val start = day * 86_400_000L
        val once = SchedulePattern.Once(ExactInterval(start, start + 300_000L))
        val series = SchedulePattern.Series(listOf(SeriesSegment(day, 600, zone.id, 25, day + 6)))
        val plan = store.proposal(TaskAdd(TaskInput("A", ref = "a")), TaskAdd(TaskInput("B", ref = "b")),
            SetSchedule("@a", once), SetSchedule("@b", series), GraphCreate("Links", "g"),
            GraphPatch("@g", listOf(GraphEdit.LinkExisting(GraphLink.Occurrence("@b", day + 1), ref = "linked"))))
        assertTrue(store.api.commit(plan.proposalId) is CommitResult.Applied)
        val a = plan.refs.getValue("a"); val b = plan.refs.getValue("b")
        val key = OccurrenceKey.Schedule(b, day + 1)
        val moved = ExactInterval(start + 43_200_000L, start + 43_800_000L)
        val reminder = ReminderPolicy(false, listOf(ReminderRule("five", ReminderWhen.BeforeStart(300_000))))
        store.apply(SetOccurrenceOverride(key, EditScope.THIS, OccurrenceEdit.MoveThis(moved)),
            SetReminders(ReminderSubject.Occurrence(key), reminder), SetReminders(ReminderSubject.Schedule(a), reminder),
            FramePush("F", listOf(a, b)), TaskAdd(TaskInput("X")))
        val before = store.state(); val frame = before.frames.single()
        suspend fun linked() = (store.api.observe(PlannerQuery.Graph(plan.refs.getValue("g"))).first() as GraphDetail).nodes.single()
        suspend fun schedule(id: String) = (store.api.observe(PlannerQuery.Schedule(id)).first() as ScheduleView).summary?.pattern
        suspend fun rules(subject: ReminderSubject) = (store.api.observe(PlannerQuery.Reminders(subject)).first() as ReminderView).policy
        suspend fun assertRestored() {
            assertEquals(before.frames, store.state().frames)
            assertEquals(before.queue, store.state().queue)
            assertEquals(once, schedule(a)); assertEquals(series, schedule(b))
            val item = (store.api.observe(PlannerQuery.Occurrence(key, zone)).first() as OccurrenceView).occurrence!!
            assertEquals(key, item.key); assertEquals(moved.startMillis, item.startMillis); assertEquals(moved.endMillis, item.endMillis)
            assertEquals(reminder, rules(ReminderSubject.Schedule(a))); assertEquals(reminder, rules(ReminderSubject.Occurrence(key)))
            val node = linked(); assertEquals(plan.refs.getValue("linked"), node.id); assertFalse(node.linkState!!.missing)
        }
        for (ids in listOf(listOf(b), listOf(b, a))) {
            val revision = store.state().revision
            val p = store.proposal(TaskRemoveSelection(ids, frame.id, revision))
            val result = store.api.commit(p.proposalId) as CommitResult.Applied
            assertEquals(revision + 1, result.revision)
            assertEquals(listOf(WorkspaceEffect.Removed(if (ids.size == 1) listOf(b) else listOf(a, b), frame.id)), result.effects)
            val after = store.state()
            assertEquals(before.queue, after.queue)
            val expected = frame.copy(items = frame.items.map { if (it.taskId in ids) it.copy(current = null) else it })
            assertEquals(expected, after.frames.single())
            assertEquals(2 - ids.size, after.frames.single().remaining)
            for (id in ids) assertNull(schedule(id))
            assertTrue(linked().linkState!!.missing)
            assertTrue(store.api.applyWorkspaceReceipt(result.requestId, WorkspaceReceiptAction.UNDO) is CommitResult.Applied)
            assertRestored()
        }
        store.reopen(); assertRestored()
    }

    @Test fun deletingFrameAppendsOnlyStillOwnedTasksAndPreservesTheirSlots() = checkFrameDeletion(keep = true)
    @Test fun deletingFrameRetiresOnlyStillOwnedTasksAndCancelsTheirSchedules() = checkFrameDeletion(keep = false)

    private fun checkFrameDeletion(keep: Boolean) = runBlocking {
        val day = java.time.LocalDate.of(2027, 4, 1).toEpochDay()
        val zone = java.time.ZoneId.of("UTC")
        val custom = ReminderPolicy(false, listOf(ReminderRule("early", ReminderWhen.BeforeStart(300_000))))
        store.apply(SetRestorePolicy(RestorePolicy.SWAP), KeepRestoredFrames(true),
            TaskAdd(TaskInput("First", ref = "a", steps = listOf(TaskStep("s", "Collect", true)))),
            TaskAdd(TaskInput("Moved", ref = "m")), TaskAdd(TaskInput("Done", ref = "d")),
            TaskAdd(TaskInput("Removed", ref = "r")), TaskAdd(TaskInput("Last", ref = "b")),
            exact("@a", java.time.OffsetDateTime.parse("2027-04-01T12:00Z"), 45),
            SetSchedule("@b", SchedulePattern.Series(listOf(SeriesSegment(day, 600, zone.id, 25, day + 6)))),
            SetReminders(ReminderSubject.Schedule("@a"), custom),
            SetReminders(ReminderSubject.Occurrence(OccurrenceKey.Schedule("@b", day + 1)), custom),
            exact("@m", java.time.OffsetDateTime.parse("2027-04-01T13:00Z"), 15),
            exact("@d", java.time.OffsetDateTime.parse("2027-04-01T14:00Z"), 10),
            FramePush("Original", listOf("@b", "@r", "@d", "@m", "@a"), ref = "f"),
            TaskFinish("@d"), TaskRemove("@r"), FrameRestore("@f", RestoreMode.SELECTED, listOf("@m")),
            FramePush("Elsewhere", listOf("@m")), TaskAdd(TaskInput("Keep at head")))
        val before = store.state()
        val target = before.frames.single { it.reason == "Original" }
        val other = before.frames.single { it.reason == "Elsewhere" }
        val live = target.items.mapNotNull { it.current }
        assertEquals(listOf("First", "Last"), live.map { it.title })
        val done = GraphLink.Task(target.items.single { it.title == "Done" }.taskId)
        val retired = GraphLink.Task(target.items.single { it.title == "Removed" }.taskId)
        suspend fun source(key: GraphLink) = (store.api.observe(PlannerQuery.Source(key)).first() as SourceView).source
        val completed = source(done)
        val removed = source(retired)
        val first = live.first().id
        val key = OccurrenceKey.Schedule(live.last().id, day + 1)
        suspend fun occurrence() = (store.api.observe(PlannerQuery.Occurrence(key, zone)).first() as OccurrenceView).occurrence
        suspend fun policy(s: ReminderSubject) = (store.api.observe(PlannerQuery.Reminders(s)).first() as ReminderView).policy
        val originalOccurrence = requireNotNull(occurrence())
        val scheduleReminder = ReminderSubject.Schedule(first)
        val occurrenceReminder = ReminderSubject.Occurrence(key)
        assertEquals(custom, policy(scheduleReminder)); assertEquals(custom, policy(occurrenceReminder))
        fun command(revision: Long) = if (keep) FrameDelete(target.id, revision) else FrameDelete(target.id, revision, keepTasks = false)
        val stale = command(before.revision)
        val preview = store.proposal(stale)
        store.apply(TaskAdd(TaskInput("Keep at tail")))
        val changed = store.state()
        assertEquals(CommitFailure.STALE_PREVIEW, (store.api.commit(preview.proposalId) as CommitResult.Rejected).code)
        assertTrue(store.api.preview(listOf(stale)) is PreviewResult.Rejected)
        assertEquals(changed, store.state())
        val ready = store.proposal(command(changed.revision))
        val diff = ready.changes.associateBy { it.entityId }
        assertTrue(diff.getValue(target.id).before is FrameSnapshot)
        assertNull(diff.getValue(target.id).after)
        for (item in live) {
            val change = diff.getValue(item.id)
            assertEquals(target.id, (change.before as TaskSnapshot).frameId)
            if (keep) {
                assertEquals(Owner.QUEUE, (change.after as TaskSnapshot).owner)
                assertFalse(diff.containsKey("schedule:${item.id}"))
            } else {
                assertNull(change.after)
                val cancel = diff.getValue("schedule:${item.id}")
                assertNotNull(cancel.before); assertNull(cancel.after)
            }
        }
        assertEquals(changed, store.state())
        val result = store.api.commit(ready.proposalId) as CommitResult.Applied
        assertEquals(changed.revision + 1, result.revision)
        assertTrue(result.effects.isEmpty())
        assertTrue(store.api.applyWorkspaceReceipt(result.requestId, WorkspaceReceiptAction.UNDO) is CommitResult.Rejected)
        suspend fun assertDeleted() {
            val after = store.state()
            assertEquals(result.revision, after.revision)
            assertEquals(if (keep) changed.queue + live else changed.queue, after.queue)
            assertEquals(listOf(other), after.frames)
            assertEquals(RestorePolicy.SWAP, after.restorePolicy)
            assertEquals(completed, source(done))
            assertEquals(removed, source(retired))
            for (item in live) {
                val linked = source(GraphLink.Task(item.id))
                if (keep) assertEquals(item.schedule, requireNotNull(linked).schedule) else assertNull(linked)
                val slot = (store.api.observe(PlannerQuery.Schedule(item.id)).first() as ScheduleView).summary
                assertEquals(if (keep) item.schedule else null, slot)
            }
            if (keep) {
                // The occurrence's parent has moved from the frame back to the queue.
                assertEquals(originalOccurrence.copy(owner = Owner.QUEUE), occurrence())
                assertEquals(custom, policy(scheduleReminder)); assertEquals(custom, policy(occurrenceReminder))
            } else {
                assertNull(occurrence())
                assertEquals(initialReminderPolicy, policy(scheduleReminder))
                assertEquals(ReminderPolicy(true, emptyList()), policy(occurrenceReminder))
            }
        }
        assertDeleted()
        store.reopen(); assertDeleted()
    }

    @Test fun deletingMixedAndReferenceOnlyFramesDoesNotTouchTheirLinkedTaskOrGraph() = runBlocking {
        val day = java.time.LocalDate.of(2027, 4, 1).toEpochDay()
        val seed = store.proposal(SetRestorePolicy(RestorePolicy.APPEND), TaskAdd(TaskInput("Existing", ref = "x")),
            exact("@x", java.time.OffsetDateTime.parse("2027-04-01T11:00Z"), 15),
            TaskAdd(TaskInput("Daily", ref = "daily")),
            SetSchedule("@daily", SchedulePattern.Series(listOf(SeriesSegment(day, 600, "UTC", 25, day + 6)))),
            GraphCreate("Project", "g"), GraphPatch("@g", listOf(
                GraphEdit.LinkExisting(GraphLink.Task("@x"), ref = "link"),
                GraphEdit.LinkExisting(GraphLink.Occurrence("@daily", day + 1), ref = "slot"),
                GraphEdit.AddNode("Generated", ref = "new"), GraphEdit.AddNode("Final", ref = "end"),
                GraphEdit.AddEdge("@link", "@slot"), GraphEdit.AddEdge("@slot", "@new"), GraphEdit.AddEdge("@new", "@end"))),
            GraphFrame("@g", "@slot", "Reference"), GraphFrame("@g", "@new", "Keep"), GraphFrame("@g", "@end", "Discard"))
        assertTrue(store.api.commit(seed.proposalId) is CommitResult.Applied)
        suspend fun graph() = store.api.observe(PlannerQuery.Graph(seed.refs.getValue("g"))).first() as GraphDetail
        val originalGraph = graph()
        val link = GraphLink.Occurrence(seed.refs.getValue("daily"), day + 1)
        suspend fun external() = (store.api.observe(PlannerQuery.Source(link)).first() as SourceView).source
        val originalOccurrence = requireNotNull(external())
        val before = store.state()
        val reference = before.frames.single { it.remaining == 0 }
        val mixed = before.frames.single { it.remaining == 1 }
        val generated = mixed.items.single { it.restorable }.current!!
        val discard = before.frames.single { it.remaining == 2 }
        val rescued = discard.items.single { it.title == "Generated" }.current!!
        val retired = discard.items.single { it.title == "Final" }.current!!
        assertTrue(discard.items.any { it.referenceOnly && it.link == link })
        store.apply(FrameDelete(mixed.id, before.revision))
        val partial = store.state()
        assertEquals(setOf(reference, discard), partial.frames.toSet())
        assertEquals(before.queue + generated, partial.queue)
        // The selected member leaves the frame inside the very same draft; the final member is retired.
        store.apply(FrameRestore(discard.id, RestoreMode.SELECTED, listOf(rescued.id)),
            FrameDelete(discard.id, partial.revision, keepTasks = false))
        val historyOnly = store.state()
        assertEquals(listOf(reference), historyOnly.frames)
        assertEquals(partial.queue + rescued, historyOnly.queue)
        store.apply(FrameDelete(reference.id, historyOnly.revision, keepTasks = false))
        suspend fun assertDeleted() {
            val after = store.state()
            assertTrue(after.frames.isEmpty())
            assertEquals(historyOnly.queue, after.queue)
            assertNull((store.api.observe(PlannerQuery.Source(GraphLink.Task(retired.id))).first() as SourceView).source)
            assertEquals(originalOccurrence, external())
            val current = graph()
            assertEquals(originalGraph.nodes, current.nodes)
            assertEquals(originalGraph.edges, current.edges)
        }
        assertDeleted()
        store.reopen(); assertDeleted()
    }

    @Test fun frameDeleteRollsBackMovesIfSnapshotDeletionFails() = runBlocking {
        store.apply(TaskAdd(TaskInput("A", ref = "a")), TaskAdd(TaskInput("B", ref = "b")),
            exact("@a", java.time.OffsetDateTime.parse("2027-04-01T12:00Z"), 45),
            FramePush("F", listOf("@a", "@b")), TaskAdd(TaskInput("X")))
        val before = store.state()
        store.db.openHelper.writableDatabase.execSQL("""
            CREATE TRIGGER reject_frame_delete BEFORE DELETE ON frames
            BEGIN SELECT RAISE(ABORT, 'keep this frame'); END
        """.trimIndent())
        for (keep in listOf(true, false)) {
            val ready = store.proposal(FrameDelete(before.frames.single().id, before.revision, keepTasks = keep))
            assertEquals(CommitFailure.STORAGE, (store.api.commit(ready.proposalId) as CommitResult.Rejected).code)
            assertEquals(before, store.state())
            store.reopen(); assertEquals(before, store.state())
        }
    }

    @Test fun frameRetireRejectsMixedOwnershipAndStalePreviewWithoutDeletingTheRest() = runBlocking {
        store.apply(FrameCreate("F", listOf(TaskInput("A"), TaskInput("B"))), TaskAdd(TaskInput("X")))
        val before = store.state(); val f = before.frames.single(); val ids = f.items.map { it.taskId }
        val stale = store.proposal(TaskRemoveSelection(ids, f.id, before.revision))
        store.apply(FrameRestore(f.id, RestoreMode.SELECTED, listOf(ids.last()), before.revision))
        val live = store.state()
        assertEquals(CommitFailure.STALE_PREVIEW, (store.api.commit(stale.proposalId) as CommitResult.Rejected).code)
        for (cmd in listOf(TaskRemoveSelection(ids, f.id, before.revision), TaskRemoveSelection(ids, f.id, live.revision),
            TaskRemoveSelection(ids, null, live.revision), QueueFinishSelection(ids, live.revision),
            FrameRestore(f.id, RestoreMode.SELECTED, ids, live.revision),
            TaskRemoveSelection(listOf(ids.first(), ids.first()), f.id, live.revision), TaskRemoveSelection(emptyList(), f.id, live.revision),
            TaskRemoveSelection(listOf(ids.first(), "missing"), f.id, live.revision))) {
            assertTrue(store.api.preview(listOf(cmd)) is PreviewResult.Rejected)
            assertEquals(live, store.state())
        }
    }

    @Test fun secondTaskWriteFailureRollsBackWholeRetirementAndSchedules() = runBlocking {
        store.apply(TaskAdd(TaskInput("A", ref = "a")), TaskAdd(TaskInput("B", ref = "b")),
            exact("@a", java.time.OffsetDateTime.parse("2027-03-01T09:00Z"), 20),
            exact("@b", java.time.OffsetDateTime.parse("2027-03-01T10:00Z"), 20))
        val before = store.state(); val ids = before.queue.map { it.id }
        store.db.openHelper.writableDatabase.execSQL("""
            CREATE TRIGGER reject_second_retire BEFORE UPDATE OF owner ON tasks
            WHEN NEW.owner IN ('REMOVED','DONE') AND EXISTS (SELECT 1 FROM tasks WHERE owner = NEW.owner)
            BEGIN SELECT RAISE(ABORT, 'second retirement'); END
        """.trimIndent())
        for (cmd in listOf(TaskRemoveSelection(ids, null, before.revision), QueueFinishSelection(ids, before.revision))) {
            val ready = store.proposal(cmd)
            assertEquals(CommitFailure.STORAGE, (store.api.commit(ready.proposalId) as CommitResult.Rejected).code)
            store.reopen(); assertEquals(before, store.state())
        }
    }

    @Test fun sqliteFailureInSecondSnapshotRollsBackEntirePush() = runBlocking {
        store.apply(TaskAdd(TaskInput("A")), TaskAdd(TaskInput("B")))
        val before = store.state()
        val preview = store.proposal(FramePush("开会", before.queue.map { it.id }))
        store.db.openHelper.writableDatabase.execSQL("""
            CREATE TRIGGER reject_second_snapshot BEFORE INSERT ON frame_items
            WHEN (SELECT COUNT(*) FROM frame_items) = 1
            BEGIN SELECT RAISE(ABORT, 'acceptance: second snapshot'); END
        """.trimIndent())
        assertEquals(CommitFailure.STORAGE, (store.api.commit(preview.proposalId) as CommitResult.Rejected).code)
        store.reopen()
        assertEquals(before, store.state())
    }
}
