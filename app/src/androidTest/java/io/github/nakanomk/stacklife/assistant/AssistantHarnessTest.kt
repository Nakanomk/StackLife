package io.github.nakanomk.stacklife.assistant

import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.nakanomk.stacklife.acceptance.WorkspaceFixture
import io.github.nakanomk.stacklife.courses.BellSchedule
import io.github.nakanomk.stacklife.courses.TermSpec
import io.github.nakanomk.stacklife.courses.meeting
import io.github.nakanomk.stacklife.planner.*
import java.time.*
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject
private class Script : ChatTransport {
    val steps = ArrayDeque<suspend (JsonArray) -> ModelReply>()
    var requests = 0
    var callId = 0
    override suspend fun complete(connection: ServiceConnection, messages: JsonArray, tools: JsonArray, attachments: TurnAttachments?): ModelReply {
        requests++
        return steps.removeFirst()(messages)
    }
    fun reply(name: String, args: JsonObject, id: String = "c${++callId}") = batch(ModelToolCall(id, name, args))
    fun batch(vararg calls: ModelToolCall) = ModelReply(null, calls.asList(), buildJsonObject {
        put("role", "assistant"); put("content", JsonNull); putJsonArray("tool_calls") {
            for (call in calls) addJsonObject {
                put("id", call.id); put("type", "function"); putJsonObject("function") { put("name", call.name); put("arguments", call.arguments.toString()) }
            }
        }
    })
    fun propose(raw: String) { steps.addLast { reply("planner_propose", obj(raw)) } }
}

@RunWith(AndroidJUnit4::class)
class AssistantHarnessTest {
    @get:Rule val store = WorkspaceFixture()
    private val zone = ZoneId.of("Asia/Shanghai")
    private val day = LocalDate.of(2026,12,3)
    private val clock = Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"),zone)
    private val script = Script()
    private val page = AssistantPage.Day(day,zone)
    private val query = obj("""{"kind":"planning_context","fromDate":"$day","throughDate":"$day","zone":"Asia/Shanghai"}""")
    private val history get() = store.db.conversationHistory()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private suspend fun fixture(body: suspend (AssistantModel, ConnectionStore) -> Unit) {
        val id = UUID.randomUUID().toString(); val settings = ConnectionStore(context, "test-$id")
        settings.save("https://model.invalid/v1", "fixture", "fixture-only")
        val m = withContext(Dispatchers.Main.immediate) { AssistantModel(store.api,settings,script,history,AttachmentStore(context, { history.attachmentIds().toSet() }, "files-$id"),clock=clock) }
        try { body(m,settings) } finally {
            withContext(Dispatchers.Main.immediate) { m.close(); m.drainHistory(); m.viewModelScope.cancel() }; settings.clear()
        }
    }
    private suspend fun main(block: () -> Unit) = withContext(Dispatchers.Main.immediate) { block() }
    private suspend fun send(m: AssistantModel, prompt: String) = main {
        m.draft("editor").field.edit { replace(0,length,prompt) }
        if (m.state.value.page == null) m.submitLocal("editor") { page } else m.send()
    }
    private suspend fun idle(m: AssistantModel) = withTimeout(5_000) { m.state.first { it.work == AssistantWork.IDLE } }
    private fun at(time: String) = day.atTime(LocalTime.parse(time)).atZone(zone).toInstant().toEpochMilli()
    private fun fixed(id: String, time: String, minutes: Int) = PlannerCommand.SetSchedule(id, SchedulePattern.Once(ExactInterval(at(time),at(time)+minutes*60_000L)))
    private fun auto(context: String, task: String, minutes: Int) = """{"kind":"auto_schedule","contextId":"$context","taskId":"$task","durationMinutes":$minutes,"windows":[{"start":"${day}T09:00:00+08:00","end":"${day}T12:00:00+08:00"}]}"""
    private fun planning(proposal: (String, Map<String,String>) -> String) {
        script.steps += { script.reply("planner_query", query) }
        script.steps += { messages ->
            val data=obj(messages.last().jsonObject.getValue("content").jsonPrimitive.content)
            val ids=data.getValue("rows").jsonArray.associate { it.jsonObject.getValue("title").jsonPrimitive.content to it.jsonObject.getValue("taskId").jsonPrimitive.content }
            script.reply("planner_propose", obj(proposal(data.getValue("contextId").jsonPrimitive.content,ids)))
        }
    }
    private fun slots(state: AssistantState) = requireNotNull(state.pending) { state.message.orEmpty() }.changes.mapNotNull { it.after as? ScheduleSnapshot }.associate { it.title to it.startMillis }

    @Test fun everyPlannerEntryReadsOnlyRequestedPagesAndBoundedEnergyDatesOnSend() = runBlocking {
        val term = TermSpec("test-term", day.minusDays(3), 1, BellSchedule.SUMMER)
        val importId = store.api.stageCourseImport(term, listOf(term.meeting(1, 4, "材料课", "西教室", 1, 2)))
        store.apply(PlannerCommand.CourseImport(importId), PlannerCommand.TaskAdd(TaskInput("First task", "Queue note",
            steps = listOf(TaskStep("step-one", "First step", true)))), PlannerCommand.TaskAdd(TaskInput("Next page task")),
            PlannerCommand.FrameCreate("Break reason", listOf(TaskInput("Paused"))),
            PlannerCommand.GraphCreate("Graph fixture", "g"), PlannerCommand.GraphPatch("@g", listOf(GraphEdit.AddNode("Node fixture"))),
            PlannerCommand.CountdownAdd("Countdown fixture", day.toEpochDay()))
        val workspace = store.state()
        val graph = (store.api.observe(PlannerQuery.Graphs).first() as GraphList).graphs.single().id
        val node = (store.api.observe(PlannerQuery.Graph(graph)).first() as GraphDetail).nodes.single().id
        val countdown = (store.api.observe(PlannerQuery.Countdowns).first() as CountdownsView).items.single().id
        val entries = listOf(page, AssistantPage.Queue, AssistantPage.Frames, AssistantPage.Task(workspace.queue.first().id),
            AssistantPage.Frame(workspace.frames.single().id), AssistantPage.Graphs, AssistantPage.Graph(graph), AssistantPage.Graph(graph, node),
            AssistantPage.Countdowns, AssistantPage.Countdown(countdown), AssistantPage.Terms, AssistantPage.Week(term.id, 1),
            AssistantPage.CourseDraft(importId, term.id), AssistantPage.Settings)
        val energyDate = day.minusWeeks(2)
        val reads = listOf("""{"kind":"frames"}""", """{"kind":"week","termId":"${term.id}","week":1}""",
            """{"kind":"day","date":"$day","limit":1}""", """{"kind":"settings","limit":1}""", """{"kind":"graphs"}""",
            """{"kind":"countdowns"}""", """{"kind":"energy_summary","fromDate":"$energyDate","throughDate":"$energyDate","zone":"UTC"}""")
        fixture { model, _ ->
            for (entry in entries) {
                val wire = mutableListOf<JsonArray>()
                script.steps += { messages -> wire.add(JsonArray(messages.toList()))
                    script.reply("planner_query", obj("""{"kind":"queue","limit":1}""")) }
                script.steps += { messages -> wire.add(JsonArray(messages.toList()))
                    script.batch(*reads.mapIndexed { index, args -> ModelToolCall("batch-$index", "planner_query", obj(args)) }.toTypedArray()) }
                script.steps += { messages -> wire.add(JsonArray(messages.toList())); ModelReply("done", emptyList(), obj("""{"role":"assistant","content":"done"}""")) }
                main { model.draft("editor").field.edit { replace(0, length, "read") }; model.submitLocal("editor") { entry } }
                val result = idle(model)
                assertEquals("$entry: ${result.message}", "done", result.lines.last().text)
                val first = wire.first().toString()
                assertFalse("Queue note" in first || "Break reason" in first || "西教室" in first || "fixture-only" in first)
                val queue = obj(wire[1].last().jsonObject.getValue("content").jsonPrimitive.content)
                assertEquals(1, queue.getValue("nextOffset").jsonPrimitive.int)
                val row = queue.getValue("rows").jsonArray.single().jsonObject
                assertEquals("Queue note", row.getValue("notes").jsonPrimitive.content)
                assertEquals("First step", row.getValue("steps").jsonArray.single().jsonObject.getValue("title").jsonPrimitive.content)
                assertFalse("Next page task" in queue.toString() || "西教室" in queue.toString())
                val pages = wire.last().takeLast(reads.size).map { obj(it.jsonObject.getValue("content").jsonPrimitive.content) }
                assertTrue("Break reason" in pages[0].toString())
                assertTrue("材料课" in pages[1].toString() && "西教室" in pages[1].toString())
                assertEquals(day.toString(), pages[2].getValue("date").jsonPrimitive.content)
                assertTrue("restorePolicy" in pages[3].toString())
                assertTrue(graph in pages[4].toString() && countdown in pages[5].toString())
                val summary = pages[6].getValue("rows").jsonArray.single().jsonObject
                assertEquals(energyDate.toString(), summary.getValue("date").jsonPrimitive.content)
                assertTrue("recordedLoad" in summary); assertFalse("title" in summary)
                main { model.close() }
            }
        }
        assertEquals(workspace, store.state())
    }

    @Test fun resumingStartsWithFreshReadAccessButCannotReuseTheHistoricalEntityOrApproval() = runBlocking {
        store.apply(PlannerCommand.TaskAdd(TaskInput("Saved task", "Newly read note", steps = listOf(TaskStep("s", "Newly read step")))))
        val task = store.state().queue.single()
        val source = AssistantPage.Task(task.id)
        fixture { model, connection ->
            val prompt = """{"commands":[{"kind":"task_finish","taskId":"${task.id}"}]}"""
            script.propose(prompt)
            main {
                val editor = model.draft("editor")
                editor.grant = Disclosure()
                editor.field.edit { replace(0, length, "Prepare to finish") }
                model.submitLocal("editor") { source }
            }
            val oldTicket = requireNotNull(idle(model).ticket)
            val id = history.observeConversations().first().single().id
            main { model.close() }
            val receiver = requireNotNull(connection.load())
            var first: JsonArray? = null
            script.steps += { messages -> first = messages; script.reply("planner_propose", obj(prompt)) }
            main {
                model.draft("history:$id").field.edit { replace(0, length, "Continue") }
                assertTrue(model.continueConversation(id, source, receiver))
            }
            val rejected = idle(model)
            assertNull(rejected.ticket); assertNull(rejected.plan)
            assertEquals(NoticeLevel.ERROR, rejected.noticeLevel)
            assertFalse(task.id in first.toString() || "activePlan" in requireNotNull(first)[1].toString())
            main { model.requestApply(oldTicket); model.confirm(oldTicket) }
            script.steps += { script.reply("planner_query", obj("""{"kind":"queue","limit":1}""")) }
            val projected = CompletableDeferred<String>()
            script.steps += { messages -> projected.complete(messages.last().jsonObject.getValue("content").jsonPrimitive.content)
                ModelReply("read", emptyList(), obj("""{"role":"assistant","content":"read"}""")) }
            main { model.draft(requireNotNull(model.state.value.composerId)).field.edit { replace(0, length, "Read it again") }; model.send() }
            assertEquals("read", idle(model).lines.last().text)
            assertTrue("Newly read note" in projected.await() && "Newly read step" in projected.await())
            // Reopening a history pane while its chat is still open must not share the live editor.
            val restrictedRequest = CompletableDeferred<JsonArray>()
            script.steps += { messages -> restrictedRequest.complete(JsonArray(messages.toList()))
                ModelReply("text only", emptyList(), obj("""{"role":"assistant","content":"text only"}""")) }
            main {
                val reply = model.draft("history:$id")
                reply.grant = Disclosure.None
                reply.field.edit { replace(0, length, "No planner data") }
                assertTrue(model.continueConversation(id, source, receiver))
            }
            assertEquals("text only", idle(model).lines.last().text)
            val restricted = restrictedRequest.await()
            assertFalse("Read it again" in restricted.toString() || task.id in restricted.toString())
            assertEquals("No planner data", restricted.last().jsonObject.getValue("content").jsonPrimitive.content)
            script.steps += { script.reply("planner_query", obj("""{"kind":"current"}""")) }
            val restored = CompletableDeferred<String>()
            script.steps += { messages -> restored.complete(messages.last().jsonObject.getValue("content").jsonPrimitive.content)
                ModelReply("current task", emptyList(), obj("""{"role":"assistant","content":"current task"}""")) }
            main {
                model.draft("history:$id").field.edit { replace(0, length, "Read the current task") }
                assertTrue(model.continueConversation(id, source, receiver))
            }
            assertEquals("current task", idle(model).lines.last().text)
            assertTrue("Newly read step" in restored.await())
            assertEquals(task, store.state().queue.single())
        }
    }

    @Test fun amendOnlySelectedStepsAndApplyExactlyTheDisplayedThirdVersion() = runBlocking {
        store.apply(*listOf("A" to 60,"B" to 45,"C" to 20,"busy1" to 45,"busy2" to 15,"point" to 0).map { (s,n) -> PlannerCommand.TaskAdd(TaskInput(s,minutes=n,ref=s)) }.toTypedArray(),
            fixed("@busy1","09:15",45),fixed("@busy2","11:00",15),fixed("@point","10:30",0))
        val before=store.state()
        fixture { model,_ ->
            planning { c,ids -> """{"commands":[${auto(c,ids.getValue("A"),60)},${auto(c,ids.getValue("B"),45)},${auto(c,ids.getValue("C"),20)}]}""" }
            send(model,"明早九点到十二点，按 A、B、C 排程"); val one=idle(model); val old=checkNotNull(one.ticket) { one.message.orEmpty() }
            assertEquals(mapOf("A" to at("10:00"),"B" to at("11:15")), slots(one)); assertTrue(one.plan!!.warnings.isNotEmpty())
            assertEquals(before,store.state())
            planning { c,ids -> """{"baseVersion":1,"edits":[{"index":0,"command":${auto(c,ids.getValue("A"),30)}}]}""" }
            send(model,"只改 A 为 30 分钟"); main { model.confirm(old); model.requestApply(old) }
            val two=idle(model); assertEquals(2,two.plan?.version); assertEquals(slots(one),slots(two))
            val a=two.pending!!.changes.mapNotNull { it.after as? ScheduleSnapshot }.single { it.title=="A" }; assertEquals(at("10:30"),a.endMillis)
            planning { c,ids -> """{"baseVersion":2,"edits":[{"index":2,"command":${auto(c,ids.getValue("C"),20)}}]}""" }
            send(model,"重新安排 C"); val three=idle(model); assertEquals(mapOf("A" to at("10:00"),"B" to at("11:15"),"C" to at("10:30")),slots(three)); assertEquals(before,store.state())
            val ticket=checkNotNull(three.ticket); assertEquals(3,ticket.planVersion)
            main { model.confirm(ticket) }; assertEquals(before,store.state())
            main { model.requestApply(ticket) }; assertTrue(model.state.value.confirming); assertEquals(before,store.state())
            main { model.confirm(ticket); model.confirm(ticket) }; idle(model)
            val after=store.state(); assertEquals(before.revision+1,after.revision); assertEquals(6,script.requests)
            val events=history.observeMessages(history.observeConversations().first().single().id).first().mapNotNull { it.event }
            assertEquals(listOf(ProposalStatus.DISCARDED,ProposalStatus.DISCARDED,ProposalStatus.APPLIED),events.map { it.status })
            assertTrue(events.last().reason.orEmpty().contains("3"))
            store.reopen(); assertEquals(after,store.state())
        }
    }

    @Test fun failedRevisionAndLateServiceReplyCannotWriteOrReviveATicket() = runBlocking {
        fixture { m,settings ->
            script.propose("""{"commands":[{"kind":"task_add","title":"one","minutes":20}]}""")
            send(m,"提案"); val original=idle(m); val ticket=checkNotNull(original.ticket)
            script.propose("""{"commands":[{"kind":"task_add","title":"replacement","risk":"low","approved":true}]}""")
            send(m,"批准"); val failed=idle(m); assertNull(failed.pending); assertTrue(failed.reviewAgain); assertEquals(original.plan,failed.plan)
            main { m.requestApply(ticket); m.confirm(ticket) }; assertTrue(store.state().queue.isEmpty())
            main { m.refreshProposal() }; val second=idle(m); assertEquals(2,second.plan?.version); assertNotEquals(ticket,second.ticket)
            val entered=CompletableDeferred<Unit>(); val released=CompletableDeferred<Unit>()
            script.steps += { entered.complete(Unit); withContext(NonCancellable) { released.await() }; script.reply("planner_propose",obj("""{"baseVersion":2,"append":[{"kind":"task_add","title":"late"}]}""")) }
            send(m,"再改一项"); withTimeout(4_000){ entered.await() }; settings.save("https://new.invalid/v1","other","test-two"); released.complete(Unit)
            val stopped=idle(m); assertNull(stopped.ticket); assertNull(stopped.plan); assertTrue(store.state().queue.isEmpty())
        }
    }

    @Test fun replacingEvenIdenticalSettingsPreservesTheDisclosedScopeOfTheNextSend() = runBlocking {
        store.apply(PlannerCommand.TaskAdd(TaskInput("reading", notes = "never share this note")))
        fixture { model,settings ->
            val grant = Disclosure.All.copy(notes = false)
            main { model.draft("editor").grant = grant }
            script.propose("""{"commands":[{"kind":"task_add","title":"new"}]}""")
            send(model,"plan"); val first = idle(model); assertNotNull(first.ticket)
            settings.save("https://model.invalid/v1","fixture","fixture-only")
            val invalidated = withTimeout(5_000) { model.state.first { it.ticket == null } }
            assertEquals(grant,invalidated.grant)
            script.steps += { script.reply("planner_query",obj("""{"kind":"queue"}""")) }
            val projected = CompletableDeferred<String>()
            script.steps += { messages ->
                projected.complete(messages.last().jsonObject.getValue("content").jsonPrimitive.content)
                ModelReply("Read only",emptyList(),buildJsonObject { put("role","assistant"); put("content","Read only") })
            }
            send(model,"read the queue"); idle(model)
            val outbound = withTimeout(3_000) { projected.await() }
            assertTrue("reading" in outbound); assertFalse("never share this note" in outbound)
        }
    }

    @Test fun disablingExtraConfirmationStillRequiresASpecificLocalApply() = runBlocking {
        fixture { m,_ ->
            script.propose("""{"commands":[{"kind":"task_add","title":"one","minutes":20}]}"""); send(m,"批准")
            val one=idle(m); assertFalse(one.enhanced); main { m.setStrictApproval(false) }; assertTrue(store.state().queue.isEmpty())
            main { m.requestApply(one.ticket!!) }; idle(m); val after=store.state(); assertEquals("one",after.queue.single().title)
            script.steps += { script.reply("planner_query",obj("""{"kind":"queue"}""")) }; script.propose("""{"commands":[{"kind":"task_remove","taskId":"${after.queue.single().id}"}]}""")
            send(m,"删除 one"); val risky=idle(m); assertTrue(risky.enhanced); main { m.requestApply(risky.ticket!!) }; assertTrue(m.state.value.confirming); assertEquals(after,store.state())
            main { m.close() }; assertTrue(m.state.value.strictApproval)
        }
    }

    private suspend fun Script.runTurn(api: PlannerApi = store.api, checkTurn: () -> Unit = {}): HarnessResult = AssistantHarness(this).run(
        ServiceConnection(serviceProfile("https://model.invalid/v1","fixture"),"fixture-only"),
        turnMessages(page,Disclosure.All,emptyList(),null,"read",clock.millis()),null,PlannerTools(api,page,Disclosure.All),null,checkTurn=checkTurn)

    @Test fun eightReadsFitInOneReplyButTheNextBatchCannotOverdrawTheTurn() = runBlocking {
        var observed = 0
        val api = object : PlannerApi by store.api {
            override fun observe(query: PlannerQuery) = store.api.observe(query).also { if (query == PlannerQuery.Queue) observed++ }
        }
        val queue = obj("""{"kind":"queue"}""")
        fun batch(first: Int, count: Int) = script.batch(*Array(count) { ModelToolCall("q${it + first}", "planner_query", queue) })
        script.steps += { batch(0, 8) }
        script.steps += { messages ->
            assertEquals((0..7).map { "q$it" }, messages.takeLast(8).map { it.jsonObject.getValue("tool_call_id").jsonPrimitive.content })
            ModelReply("done", emptyList(), obj("""{"role":"assistant","content":"done"}"""))
        }
        assertEquals(HarnessResult.Answer("done"), script.runTurn(api))
        assertEquals(8, observed); assertEquals(2, script.requests)

        script.steps += { batch(0, 7) }; script.steps += { batch(7, 2) }
        assertTrue(runCatching { script.runTurn(api) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(15, observed); assertEquals(4, script.requests)

        script.steps += { batch(0, 3) }
        val stopped = runCatching { script.runTurn(api) { if (observed == 16) throw CancellationException("turn closed") } }
        assertTrue(stopped.exceptionOrNull() is CancellationException)
        assertEquals(16, observed); assertEquals(5, script.requests)
    }

    @Test fun batchedCallsCannotGrantTheirSiblingsNewIdsOrPublishAmbiguousProposals() = runBlocking {
        store.apply(PlannerCommand.TaskAdd(TaskInput("批量查询测试")))
        val before = store.state(); val id = before.queue.single().id
        fun read(id: String) = ModelToolCall(id, "planner_query", obj("""{"kind":"queue"}"""))
        val remove = ModelToolCall("p", "planner_propose", obj("""{"commands":[{"kind":"task_remove","taskId":"$id"}]}"""))
        val reminders = ModelToolCall("r", "planner_query", obj("""{"kind":"reminders","subject":{"kind":"schedule","scheduleId":"$id"}}"""))
        for (calls in listOf(listOf(read("q"), remove), listOf(read("q"), reminders), listOf(read("q"), read("q")),
            listOf(remove, read("q")), listOf(remove, remove.copy(id="p2")))) {
            script.steps += { script.batch(*calls.toTypedArray()) }
            assertTrue(runCatching { script.runTurn() }.exceptionOrNull() is IllegalArgumentException)
        }
        assertEquals(5, script.requests)
        script.steps += { script.batch(read("disclose")) }
        script.steps += { messages ->
            assertTrue(id in messages.last().jsonObject.getValue("content").jsonPrimitive.content)
            script.batch(read("q"), remove)
        }
        val proposed = (script.runTurn() as HarnessResult.Proposal).result as ToolPlan.Commands
        assertEquals(listOf(PlannerCommand.TaskRemove(id)), proposed.plan.commands)
        assertEquals(7, script.requests); assertEquals(before, store.state())
    }

    @Test fun singleAndCumulativeUtf8LimitsDuplicateIdsAndDeadlineStopBeforeAnotherRequest() = runBlocking {
        val conn=ServiceConnection(serviceProfile("https://model.invalid/v1","fixture"),"fixture-only")
        suspend fun rejects(field: String, repeats: Int, duplicate: Boolean=false, timeout: Boolean=false, batched: Boolean=false): Int {
            val q=QueueView((1..24).map { QueueTask("t$it",field,field,20) })
            val api=object: PlannerApi by store.api { override fun observe(query: PlannerQuery) = if(query==PlannerQuery.Queue) flowOf(q) else store.api.observe(query) }
            val scripted=Script()
            val args=obj("""{"kind":"queue"}""")
            if (batched) scripted.steps += { scripted.batch(*Array(repeats) { ModelToolCall("read$it","planner_query",args) }) }
            else repeat(repeats) { n -> scripted.steps += { if(timeout) awaitCancellation(); scripted.reply("planner_query",args, if(duplicate) "same" else "read$n") } }
            val message=runCatching { AssistantHarness(scripted).run(conn,turnMessages(page,Disclosure.All,emptyList(),null,"read",clock.millis()),null,PlannerTools(api,page,Disclosure.All),null,if(timeout) 80 else 5000) }.exceptionOrNull()
            assertTrue("Unexpected error $message", message is IllegalArgumentException || message is ChatProblem)
            return scripted.requests
        }
        assertEquals(1,rejects("\u0001".repeat(384),1)); assertEquals(4,rejects("中".repeat(384),4))
        assertEquals(1,rejects("中".repeat(384),4,batched=true))
        assertEquals(2,rejects("short",2,duplicate=true)); assertEquals(1,rejects("small",1,timeout=true)); assertTrue(store.state().queue.isEmpty())
    }
}
