package io.github.nakanomk.stacklife.assistant

import io.github.nakanomk.stacklife.courses.CourseMeeting
import io.github.nakanomk.stacklife.courses.TermSpec
import io.github.nakanomk.stacklife.planner.*
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AssistantPlanTest {
    private val day = PlannerQuery.Day(LocalDate.parse("2026-12-03"), ZoneId.of("Asia/Shanghai"))
    private val page = AssistantPage.Day(day.date, day.zone)
    private fun at(h: Int, m: Int = 0) = day.startMillis + (60*h + m)*60_000L
    private fun event(id: String, h: Int, m: Int, minutes: Int) = AgendaOccurrence(OccurrenceKey.Schedule(id),"busy", "private event note",
        at(h,m),at(h,m)+minutes*60_000L,false,1)
    private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject
    private val query = obj("""{"kind":"planning_context","fromDate":"2026-12-03","throughDate":"2026-12-03","zone":"Asia/Shanghai"}""")
    private val hours = """[{"start":"2026-12-03T09:00:00+08:00","end":"2026-12-03T12:00:00+08:00"}]"""
    private fun auto(context: String, id: String, options: String = "") = """{"kind":"auto_schedule","taskId":"$id","contextId":"$context","windows":$hours$options}"""
    private fun batch(vararg steps: String) = obj("""{"commands":[${steps.joinToString(",")}]}""")
    private fun patch(version: Int, index: Int, step: String) = obj("""{"baseVersion":$version,"edits":[{"index":$index,"command":$step}]}""")
    private fun plan(p: ToolPlan) = (p as ToolPlan.Commands).plan
    private inline fun rejected(block: () -> Unit) { try { block(); fail("Expected rejection") } catch (_: IllegalArgumentException) {} }

    private inner class Facts : PlannerApi {
        var revision = 4L
        var tasks = listOf(QueueTask("A","Alpha","private note",60),QueueTask("B","Bravo","",45),QueueTask("C","Charlie","",20))
        var queue = tasks.map { it.id }.toSet()
        var tray = tasks
        var pending: List<PendingOccurrence> = emptyList()
        var events = listOf(event("first",9,15,45),event("second",11,0,15),event("point",10,30,0))
        var dayReads = 0
        var afterTask: (() -> Unit)? = null
        var policy = RestorePolicy.PREPEND
        fun turn() = PlannerTools(this,page,Disclosure(extra=setOf(ReadArea.WORKSPACE,ReadArea.DAY)),at(8)-86_400_000)
        override fun observe(query: PlannerQuery) = flowOf<QueryResult>(when (query) {
            PlannerQuery.Schedule("") -> ScheduleView(revision,null)
            is PlannerQuery.Task -> TaskView(tasks.find { it.id==query.taskId }).also { afterTask?.invoke() }
            PlannerQuery.Queue -> QueueView(tasks.filter { it.id in queue })
            PlannerQuery.Settings -> PolicyView(policy)
            is PlannerQuery.Day -> { dayReads++; DayPlan(query,revision,tray,events.filter {
                ExactInterval(it.startMillis,it.endMillis).intersects(query.startMillis,query.endMillis) }, pending) }
            is PlannerQuery.Occurrence -> OccurrenceView(revision,events.firstOrNull { it.key == query.key }, pending.find { it.key == query.key })
            else -> error("Unexpected read $query")
        })
        override suspend fun preview(commands: List<PlannerCommand>): PreviewResult = error("unexpected preview")
        override suspend fun commit(proposalId: String): CommitResult = error("unexpected commit")
        override suspend fun applyWorkspaceReceipt(requestId: String, action: WorkspaceReceiptAction): CommitResult = error("receipt")
        override fun discard(proposalId: String): Unit = error("discard")
        override fun stageCourseImport(term: TermSpec, meetings: List<CourseMeeting>, source: String): String = error("import")
        override fun discardCourseImport(draftId: String): Unit = error("import")
    }
    private suspend fun PlannerTools.context() = query(this@AssistantPlanTest.query).jsonObject.getValue("contextId").jsonPrimitive.content

    @Test fun originalIndicesIncludeFailuresAndOnlyEditedStepsAcquireNewSlots() = runBlocking {
        val facts = Facts(); val tools = facts.turn(); val ctx = tools.context()
        val v1 = plan(tools.proposal(batch(auto(ctx,"A"),auto(ctx,"B"),auto(ctx,"C"))))
        assertEquals(listOf(at(10),at(11,15),null),v1.steps.map { it.slot?.startMillis }); assertEquals(2,v1.commands.size)
        assertEquals(4L,v1.baseRevision); assertEquals(1,v1.warnings.size)
        val projected = v1.modelContext().toString(); assertFalse(ctx in projected || "private note" in projected || "commands" in projected)
        val fresh = facts.turn()
        rejected { fresh.proposal(patch(1,0,auto(ctx,"A",",\"durationMinutes\":30")),v1) }
        val partial = facts.turn()
        val partialId = partial.query(JsonObject(query + ("limit" to JsonPrimitive(1)))).jsonObject.getValue("contextId").jsonPrimitive.content
        rejected { partial.proposal(patch(1,2,auto(partialId,"C")),v1) }
        val c2 = fresh.context(); val v2 = plan(fresh.proposal(patch(1,0,auto(c2,"A",",\"durationMinutes\":30")),v1))
        assertEquals(at(10,30),v2.steps[0].slot!!.endMillis)
        assertSame(v1.steps[1],v2.steps[1]); assertSame(v1.steps[2],v2.steps[2]); assertEquals(2,v2.version)
        val next = facts.turn(); val c3 = next.context(); val v3 = plan(next.proposal(patch(2,2,auto(c3,"C")),v2))
        assertEquals(at(10,30),v3.steps[2].slot!!.startMillis); assertEquals(at(10,50),v3.steps[2].slot!!.endMillis)
        assertEquals(3,v3.commands.size); assertEquals(0,v3.warnings.size)
        facts.revision++
        rejected { facts.turn().proposal(obj("""{"baseVersion":3,"remove":[2]}"""),v3) }
        facts.events += event("new",10,0,30)
        val checked = facts.turn().recheck(v3)
        assertEquals(5L,checked.baseRevision); assertEquals(4,checked.version); assertEquals(at(10,30),checked.steps[0].slot!!.startMillis)
    }

    @Test fun paginationGrantsOnlyReturnedTasksAndTruncatedBusyProjectionStillBlocksLocalAllocation() = runBlocking {
        val f = Facts(); f.events = (0 until 128).map { i -> AgendaOccurrence(OccurrenceKey.Schedule("x$i"),"", "",at(1)+i*2000,at(1)+i*2000+1000,false,1) } + event("last",9,0,180)
        val t=f.turn(); val page1=t.query(JsonObject(query + ("limit" to JsonPrimitive(1)))).jsonObject
        val ctx=page1.getValue("contextId").jsonPrimitive.content
        assertEquals(129,page1.getValue("busyCount").jsonPrimitive.int); assertTrue(page1.getValue("busyTruncated").jsonPrimitive.boolean)
        assertEquals(128,page1.getValue("busy").jsonArray.size); assertEquals("A",page1.getValue("rows").jsonArray.single().jsonObject.getValue("taskId").jsonPrimitive.content)
        rejected { t.proposal(batch(auto(ctx,"B"))) }
        val v=plan(t.proposal(batch(auto(ctx,"A")))); assertTrue(v.commands.isEmpty()); assertNotNull(v.steps.single().reason)
        val second=t.query(JsonObject(query + mapOf("offset" to JsonPrimitive(1),"limit" to JsonPrimitive(1)))).jsonObject
        assertEquals(ctx,second.getValue("contextId").jsonPrimitive.content); assertEquals(1,f.dayReads)
        val different = query.toMutableMap().also { it["fromDate"]=JsonPrimitive("2026-12-02") }
        t.query(JsonObject(different)); different["fromDate"]=JsonPrimitive("2026-12-01")
        rejected { t.query(JsonObject(different)) }
    }

    @Test fun recheckingAFullStepReplacementCannotEraseProgressChangedInTheMeantime() = runBlocking {
        val f = Facts()
        val old = TaskStep("keep", "First")
        f.tasks = listOf(f.tasks.first().copy(steps = listOf(old)))
        val tools = PlannerTools(f, AssistantPage.Queue, Disclosure(steps = true))
        tools.query(obj("""{"kind":"current"}"""))
        val p = plan(tools.proposal(batch("""{"kind":"task_edit","taskId":"A","steps":[{"id":"keep","title":"First revised","checked":false}]}""")))
        f.tasks = listOf(f.tasks.single().copy(steps = listOf(old.copy(checked = true))))
        f.revision++
        rejected { tools.recheck(p) }
        assertEquals(listOf(old.copy(checked = true)), f.tasks.single().steps)
    }

    @Test fun pendingAndParentTasksAllocateInOneCalendarWithExactDurationsAndStableLockedSlots() = runBlocking {
        val f = Facts()
        f.events = emptyList()
        val date = day.date.toEpochDay()
        fun pending(d: Long) = PendingOccurrence(OccurrenceKey.Schedule("series", d), "This instance", "private pending note",
            Owner.FRAME, TaskIcon.TASK, ExactInterval(at(7), at(7, 10) + 123L), false, 4)
        f.pending = listOf(pending(date - 1), pending(date))
        val tools = f.turn()
        val first = tools.query(JsonObject(query + ("limit" to JsonPrimitive(3)))).jsonObject
        val ctx = first.getValue("contextId").jsonPrimitive.content
        assertEquals(5, first.getValue("total").jsonPrimitive.int)
        val rows = tools.query(JsonObject(query + ("offset" to JsonPrimitive(3)))).jsonObject.getValue("pendingOccurrences").jsonArray
        assertFalse("private pending note" in rows.toString())
        val tokens = rows.map { it.jsonObject.getValue("occurrenceId").jsonPrimitive.content }
        fun occurrence(token: String, context: String = ctx) =
            """{"kind":"auto_schedule_occurrence","contextId":"$context","occurrenceId":"$token","windows":$hours}"""
        val other = tools.query(JsonObject(query + mapOf("fromDate" to JsonPrimitive(day.date.minusDays(1).toString()), "limit" to JsonPrimitive(1)))).jsonObject
        rejected { tools.proposal(batch(occurrence(tokens[0], other.getValue("contextId").jsonPrimitive.content))) }
        fun explicit(scope: String) = """{"kind":"set_occurrence_override","occurrenceId":"${tokens[0]}","scope":"$scope","pattern":{"kind":"clear"}}"""
        rejected { tools.proposal(batch(explicit("FOLLOWING"))) }
        assertEquals(PlannerCommand.SetOccurrenceOverride(f.pending[0].key, EditScope.THIS), plan(tools.proposal(batch(explicit("THIS")))).commands.single())
        val finish = """{"kind":"set_occurrence_completion","occurrenceId":"${tokens[0]}","completed":true}"""
        assertEquals(PlannerCommand.SetOccurrenceCompletion(f.pending[0].key, true), plan(tools.proposal(batch(finish))).commands.single())
        rejected { tools.proposal(batch(occurrence(tokens[0]), finish)) }
        rejected { tools.proposal(batch(occurrence(tokens[0]), occurrence(tokens[0]))) }
        rejected { tools.proposal(batch(occurrence(tokens[0]), explicit("THIS"))) }
        val v = plan(tools.proposal(batch(occurrence(tokens[0]), auto(ctx, "B"), occurrence(tokens[1]))))
        val firstSlot = ExactInterval(at(9), at(9, 10) + 123L)
        val taskSlot = ExactInterval(firstSlot.endMillis, at(9, 55) + 123L)
        val lastSlot = ExactInterval(taskSlot.endMillis, at(10, 5) + 246L)
        assertEquals(listOf(firstSlot,taskSlot,lastSlot), v.steps.map { it.slot })
        assertEquals(PlannerCommand.SetOccurrenceOverride(f.pending[0].key, EditScope.THIS, OccurrenceEdit.MoveThis(firstSlot), f.revision), v.commands.first())
        assertEquals(PlannerCommand.SetOccurrenceOverride(f.pending[1].key, EditScope.THIS, OccurrenceEdit.MoveThis(lastSlot), f.revision), v.commands.last())
        val revisedTurn = f.turn(); val ctx2 = revisedTurn.context()
        val patched = plan(revisedTurn.proposal(patch(1,1,auto(ctx2,"B",",\"durationMinutes\":20")),v))
        assertEquals(lastSlot, patched.steps.last().slot); assertEquals(at(9,30)+123L, patched.steps[1].slot!!.endMillis)
        f.revision++; f.events = listOf(event("busy", 9, 0, 25))
        val recheck = f.turn().recheck(v)
        assertEquals(at(9,25), recheck.steps.first().slot!!.startMillis)
        assertEquals(f.pending[0].key, (recheck.commands.first() as PlannerCommand.SetOccurrenceOverride).key)
        f.pending = f.pending.drop(1)
        rejected { f.turn().recheck(v) }
    }

    @Test fun staleUnversionedTaskFactsAreRejectedAndPrivateRecheckNeverExportsOccurrenceCapabilities() = runBlocking {
        val f=Facts(); val t=f.turn(); val ctx=t.context(); f.afterTask={ f.revision++ }
        rejected { t.proposal(batch(auto(ctx,"A"))) }; f.afterTask=null
        val turn=f.turn(); val rows=turn.query(obj("""{"kind":"current"}""")).jsonObject.getValue("rows").jsonArray
        val token=rows.first().jsonObject.getValue("occurrenceId").jsonPrimitive.content
        val raw="""{"kind":"set_occurrence_completion","occurrenceId":"$token","completed":true}"""
        val v=plan(turn.proposal(batch(raw))); f.revision++
        val moved = f.events.first().let { it.copy(startMillis=it.startMillis+86_400_000,endMillis=it.endMillis+86_400_000,version=2) }
        f.events = listOf(moved) + f.events.drop(1)
        rejected { PlannerTools(f,page,Disclosure(),at(8)).recheck(v) }
        val fresh=f.turn(); val next=fresh.recheck(v); assertEquals(v.commands,next.commands); assertEquals(f.revision,next.baseRevision)
        val reminted=next.steps.single().input.getValue("occurrenceId").jsonPrimitive.content
        assertNotEquals(token,reminted); assertFalse(token in next.modelContext().toString() || reminted in next.modelContext().toString())
        rejected { fresh.proposal(batch(raw)) }; rejected { fresh.proposal(batch(raw.replace(token,reminted))) }
        val editTurn=f.turn(); editTurn.query(obj("""{"kind":"queue"}"""))
        val edit=plan(editTurn.proposal(batch("""{"kind":"task_edit","taskId":"A","minutes":31}""")))
        f.tasks=f.tasks.map { if (it.id=="A") it.copy(notes="new hidden note") else it }; f.revision++
        val rechecked=f.turn().recheck(edit)
        assertEquals(PlannerCommand.TaskEdit("A",minutes=31),rechecked.commands.single())
        assertFalse("hidden note" in rechecked.modelContext().toString())
    }

    @Test fun explicitAndImplicitDurationsPreserveRootAndDefaultPolicies() = runBlocking {
        val f=Facts(); val one=ScheduleSummary("A",SchedulePattern.Once(ExactInterval(at(9),at(9,30)+500)))
        val defaults=TaskScheduleDefaults(reminders=listOf(ReminderRule("local",ReminderWhen.BeforeStart(0))))
        f.tasks=listOf(f.tasks[0].copy(schedule=one),f.tasks[1].copy(schedule=one.copy(id="B",enabled=false)),f.tasks[2].copy(scheduleDefaults=defaults))
        f.tray=f.tasks.drop(1); f.events=listOf(event("A",9,0,30).copy(endMillis=at(9,30)+500,taskId="A",owner=Owner.QUEUE),event("other",9,0,15))
        val t=f.turn(); val c=t.context(); t.query(obj("""{"kind":"task","taskId":"A"}"""))
        val p=plan(t.proposal(batch(auto(c,"A"),auto(c,"B"),auto(c,"C"))))
        val moved=p.commands[0] as PlannerCommand.SetSchedule
        assertTrue(moved.enabled); assertEquals("A",moved.id); assertEquals(ExactInterval(at(9,15),at(9,45)+500),(moved.pattern as SchedulePattern.Once).interval)
        assertNotNull(p.steps[1].reason)
        val placed=p.commands[1] as PlannerCommand.PlaceTask; assertNull(placed.defaultsOverride); assertEquals(4L,placed.expectedRevision)
        val make="""{"kind":"task_add","title":"New","ref":"new"}"""
        val v=plan(t.proposal(batch(make,auto(c,"@new")))); assertEquals(30*60_000L,(v.commands.last() as PlannerCommand.PlaceTask).durationMillis); assertNotNull(v.steps.last().assumption)
        val repeat="""{"kind":"task_add","title":"Repeat","ref":"r","scheduleDefaults":{"repeat":{"unit":"DAILY"}}}"""
        val manual=plan(t.proposal(batch(repeat,auto(c,"@r")))); assertEquals(1,manual.commands.size); assertNotNull(manual.steps.last().reason)
        rejected { t.proposal(patch(v.version,0,repeat.replace("\"r\"","\"new\"")),v) }
    }
    @Test fun frozenClockAndOriginalTaskOwnershipPreventPastBookingsAndSeriesFlattening() = runBlocking {
        val f = Facts()
        val series = SchedulePattern.Series(listOf(SeriesSegment(day.date.toEpochDay(),9*60,day.zone.id,30)))
        f.tasks = f.tasks.map { if (it.id=="B") it.copy(schedule=ScheduleSummary("B",series)) else it }
        f.tray = listOf(f.tasks[0]); f.queue = setOf("A","B"); f.events = emptyList()
        val now = at(11,37)+325
        val t = PlannerTools(f,page,Disclosure(extra=setOf(ReadArea.WORKSPACE)),now)
        val c = t.context()
        for (id in listOf("B","C")) t.query(obj("""{"kind":"task","taskId":"$id"}"""))
        val p = plan(t.proposal(batch(auto(c,"A",",\"durationMinutes\":10"),auto(c,"B"),auto(c,"C"))))
        assertEquals(ExactInterval(now,now+600_000L),p.steps[0].slot); assertEquals(1,p.commands.size)
        assertNotNull(p.steps[1].reason); assertNotNull(p.steps[2].reason)
        val outside = PlannerTools(f,page,Disclosure(),at(12))
        val past = plan(outside.proposal(batch(auto(outside.context(),"A",",\"durationMinutes\":0"))))
        assertNull(past.steps.single().slot)
        fun windows(n:Int) = auto(c,"A").replace(hours,List(n) { hours.removePrefix("[").removeSuffix("]") }.joinToString(",","[","]"))
        val widest = plan(t.proposal(batch(windows(28)))); assertNotNull(widest.steps.single().reason)
        rejected { t.proposal(batch(windows(29))) }
    }


    @Test fun privateRecheckCanRebuildWindowsAccumulatedAcrossSeparateTwoWindowTurns() = runBlocking {
        val f = Facts(); f.events = emptyList()
        var previous: AssistantPlan? = null
        for ((n, id) in listOf("A","B","C").withIndex()) {
            val d = day.date.plusDays(n.toLong()).toString(); val turn=f.turn()
            val ctx = turn.query(obj(query.toString().replace(day.date.toString(),d))).jsonObject.getValue("contextId").jsonPrimitive.content
            val step = auto(ctx,id).replace(day.date.toString(),d)
            val args = previous?.let { obj("""{"baseVersion":${it.version},"append":[$step]}""") } ?: batch(step)
            previous = plan(turn.proposal(args,previous))
        }
        val accumulated = requireNotNull(previous); f.revision++
        val fresh = f.turn().recheck(accumulated)
        assertEquals(4,fresh.version); assertEquals(accumulated.steps.map { it.slot },fresh.steps.map { it.slot })
        assertEquals(3,fresh.commands.size); assertEquals(f.revision,fresh.baseRevision)
    }

    @Test fun invalidPatchesAliasesDependenciesAndStepLimitRejectWholeBatch() = runBlocking {
        val f=Facts(); val t=f.turn(); val c=t.context(); val add="""{"kind":"task_add","title":"@literal","ref":"a"}"""
        val base=plan(t.proposal(batch(add,auto(c,"@a"))))
        for (raw in listOf("""{"baseVersion":2,"remove":[1]}""","""{"baseVersion":1,"remove":[0]}""",
            """{"baseVersion":1,"remove":[1,1]}""","""{"baseVersion":1,"remove":[2]}""","""{"baseVersion":1,"append":[]}"""))
            rejected { t.proposal(obj(raw),base) }
        rejected { t.proposal(batch(add),base) }
        rejected { t.proposal(batch(auto(c,"A",",\"afterTaskIds\":[\"C\"]"))) }
        rejected { t.proposal(batch(auto(c,"A",",\"afterTaskIds\":[\"B\"]"),auto(c,"B",",\"afterTaskIds\":[\"A\"]"))) }
        val forward=plan(t.proposal(batch(auto(c,"B",",\"afterTaskIds\":[\"A\"]"),auto(c,"A"))))
        assertEquals(listOf(at(11,15),at(10)),forward.steps.map { it.slot!!.startMillis })
        val absent=plan(t.proposal(batch(auto(c,"A",",\"durationMinutes\":180"),auto(c,"B",",\"afterTaskIds\":[\"A\"]"),auto(c,"C"))))
        assertEquals(listOf(null,null,at(10)),absent.steps.map { it.slot?.startMillis }); assertNotNull(absent.steps[1].reason)
        val orphan=plan(t.proposal(batch(auto(c,"A"),auto(c,"C",",\"afterTaskIds\":[\"A\"]"))))
        rejected { t.proposal(obj("""{"baseVersion":1,"remove":[0],"append":[${auto(c,"A")}]}"""),orphan) }
        val plain="""{"kind":"task_add","title":"New"}"""
        val max=plan(t.proposal(batch(*Array(64) { plain }))); assertEquals(64,max.commands.size)
        rejected { t.proposal(obj("""{"baseVersion":1,"append":[$plain]}"""),max) }; rejected { t.proposal(batch(*Array(65) { plain })) }
    }

    @Test fun swappingProducerAliasesRequiresExplicitlyChangingTheirLockedConsumer() = runBlocking {
        val f = Facts(); val t = f.turn(); val c = t.context()
        fun add(title: String, ref: String) = """{"kind":"task_add","title":"$title","ref":"$ref"}"""
        val v = plan(t.proposal(batch(add("First","a"),add("Second","b"),auto(c,"@a"))))
        val changes = """{"index":0,"command":${add("First","c")}},{"index":1,"command":${add("Second","a")}}"""
        rejected { t.proposal(obj("""{"baseVersion":1,"edits":[$changes]}"""),v) }
        val revised = plan(t.proposal(obj("""{"baseVersion":1,"edits":[$changes,{"index":2,"command":${auto(c,"@a")}}]}"""),v))
        assertEquals("Second",revised.steps.last().label); assertEquals("@a",(revised.commands.last() as PlannerCommand.PlaceTask).id)
    }

    @Test fun restoringAllUsesCurrentMembersAndSwapMovesTheFormerQueueOut() = runBlocking {
        val f=Facts(); f.policy=RestorePolicy.SWAP; val t=f.turn(); val c=t.context()
        val create = """{"kind":"frame_create","reason":"Hold","ref":"f","tasks":[{"title":"First","ref":"a","minutes":25},{"title":"Second","ref":"b","minutes":35}]}"""
        val select = """{"kind":"frame_restore","frameId":"@f","mode":"selected","taskIds":["@a"]}"""
        val push = """{"kind":"frame_push","taskIds":["@a"],"ref":"secondFrame"}"""
        val all = """{"kind":"frame_restore","frameId":"@f","mode":"all"}"""
        val v=plan(t.proposal(batch(create,select,push,all,auto(c,"@a"),auto(c,"@b"),auto(c,"A"))))
        assertNotNull(v.steps[4].reason); assertEquals(35*60_000L,(v.steps[5].command as PlannerCommand.PlaceTask).durationMillis)
        assertNotNull(v.steps[6].reason)
        rejected { t.proposal(batch(create,select,push,select,auto(c,"@a"))) }
    }

    @Test fun generatingTemplatesGivesRestoredAliasesTheirEffectiveMinutesAndOnlyWarnsForDefault() = runBlocking {
        val f=Facts(); val t=f.turn(); val c=t.context()
        val graph = """{"kind":"graph_create","ref":"g","title":"G"}"""
        val nodes = """{"kind":"graph_patch","graphId":"@g","edits":[{"kind":"add_node","ref":"n","title":"Draft"},{"kind":"add_node","ref":"m","title":"Deliver"},{"kind":"edit_node","nodeId":"@n","minutes":17},{"kind":"add_edge","from":"@n","to":"@m"}]}"""
        val generate = """{"kind":"graph_frame","graphId":"@g","goalId":"@m","ref":"f","taskRefs":{"@n":"a","@m":"b"}}"""
        val select = """{"kind":"frame_restore","frameId":"@f","mode":"selected","taskIds":["@a"]}"""
        val all = """{"kind":"frame_restore","frameId":"@f","mode":"all"}"""
        val v = plan(t.proposal(batch(graph,nodes,generate,select,auto(c,"@a"),all,auto(c,"@b"))))
        assertEquals(17*60_000L,(v.steps[4].command as PlannerCommand.PlaceTask).durationMillis); assertNull(v.steps[4].assumption)
        assertEquals(30*60_000L,(v.steps[6].command as PlannerCommand.PlaceTask).durationMillis)
        val assumption=requireNotNull(v.steps[6].assumption); assertEquals(1,v.summary.split(assumption).size-1)
        assertEquals(1,v.warnings.size); assertNull((v.steps[6].command as PlannerCommand.PlaceTask).defaultsOverride)
    }

    @Test fun privateRecheckFindsOriginalQueueIdAfterReorderingAndDoesNotGrantIdsToCaller() = runBlocking {
        val f=Facts()
        fun onQueue() = PlannerTools(f,AssistantPage.Queue,Disclosure(),at(8))
        val t=onQueue(); t.query(obj("""{"kind":"current","limit":1}"""))
        val edit = """{"kind":"task_edit","taskId":"A","minutes":25}"""
        val v=plan(t.proposal(batch(edit))); f.tasks=f.tasks.reversed(); f.revision++
        val stale=onQueue(); val refreshed=stale.recheck(v)
        assertEquals(listOf(PlannerCommand.TaskEdit("A",minutes=25)),refreshed.commands)
        rejected { stale.proposal(batch(edit)) }; rejected { stale.proposal(batch(edit.replace("\"A\"","\"C\""))) }
        f.queue = f.queue - "A"; f.revision++
        rejected { onQueue().recheck(v) }
    }

    @Test fun recheckOfFormerTrayTaskRecognizesLiveOneOffButStillHonorsNarrowedDateScope() = runBlocking {
        val f=Facts(); f.events=emptyList()
        val t=f.turn(); val c=t.context(); val v=plan(t.proposal(batch(auto(c,"A"))))
        assertTrue(v.commands.single() is PlannerCommand.PlaceTask)
        val original = ExactInterval(at(13),at(13,45))
        f.tasks=f.tasks.map { if (it.id=="A") it.copy(schedule=ScheduleSummary("A",SchedulePattern.Once(original))) else it }
        f.tray=f.tasks.filter { it.id!="A" }; f.events=listOf(event("A",13,0,45).copy(taskId="A",owner=Owner.QUEUE)); f.revision++
        val scoped=PlannerTools(f,page,Disclosure(),at(8))
        val next=scoped.recheck(v)
        assertEquals(PlannerCommand.SetSchedule("A",SchedulePattern.Once(ExactInterval(at(9),at(9,45))),expectedRevision=f.revision),next.commands.single())
        f.events=emptyList(); f.tasks=f.tasks.map { if (it.id=="A") it.copy(schedule=ScheduleSummary("A",SchedulePattern.Once(ExactInterval(at(38),at(39))))) else it }; f.revision++
        rejected { scoped.recheck(v) }
        assertTrue(f.turn().recheck(v).commands.single() is PlannerCommand.SetSchedule)
    }

    @Test fun explicitRetimeReleasesOnlyItsOwnOriginalAndIntermediateReservations() = runBlocking {
        val f=Facts(); f.tray=f.tasks.drop(1)
        f.events=listOf(event("A",9,0,60).copy(taskId="A",owner=Owner.QUEUE),event("unrelated",9,15,15))
        f.tasks=f.tasks.map { if (it.id=="A") it.copy(schedule=ScheduleSummary("A",SchedulePattern.Once(ExactInterval(at(9),at(10))))) else it }
        fun move(h: Int) = """{"kind":"set_schedule","scheduleId":"A","pattern":{"kind":"once","start":"2026-12-03T${h}:00:00+08:00","durationMinutes":60}}"""
        suspend fun arrange(): AssistantPlan {
            val t=f.turn(); t.query(obj("""{"kind":"current"}""")); val c=t.context()
            return plan(t.proposal(batch(move(10),move(11),auto(c,"B",",\"durationMinutes\":60"),auto(c,"C",",\"durationMinutes\":30"))))
        }
        val overlap=arrange(); assertEquals(ExactInterval(at(9,30),at(10,30)),overlap.steps[2].slot)
        assertEquals(ExactInterval(at(10,30),at(11)),overlap.steps[3].slot)
        f.events=f.events.take(1); f.revision++
        assertEquals(ExactInterval(at(9),at(10)),arrange().steps[2].slot)
    }
}
