package io.github.nakanomk.stacklife.assistant

import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.nakanomk.stacklife.acceptance.WorkspaceFixture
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
    fun reply(name: String, args: JsonObject, id: String = "c${++callId}"): ModelReply {
        val call = buildJsonObject { put("id", id); put("type", "function"); putJsonObject("function") { put("name", name); put("arguments", args.toString()) } }
        return ModelReply(null, listOf(ModelToolCall(id, name, args)), buildJsonObject { put("role", "assistant"); put("content", JsonNull); putJsonArray("tool_calls") { add(call) } })
    }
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

    @Test fun singleAndCumulativeUtf8LimitsDuplicateIdsAndDeadlineStopBeforeAnotherRequest() = runBlocking {
        val conn=ServiceConnection(serviceProfile("https://model.invalid/v1","fixture"),"fixture-only")
        suspend fun rejects(field: String, repeats: Int, duplicate: Boolean=false, timeout: Boolean=false): Int {
            val q=QueueView((1..24).map { QueueTask("t$it",field,field,20) })
            val api=object: PlannerApi by store.api { override fun observe(query: PlannerQuery) = if(query==PlannerQuery.Queue) flowOf(q) else store.api.observe(query) }
            val scripted=Script(); repeat(repeats) { n -> scripted.steps += { if(timeout) awaitCancellation(); scripted.reply("planner_query",obj("""{"kind":"queue"}"""), if(duplicate) "same" else "read$n") } }
            val message=runCatching { AssistantHarness(scripted).run(conn,turnMessages(page,Disclosure.All,emptyList(),null,"read",clock.millis()),null,PlannerTools(api,page,Disclosure.All),null,if(timeout) 80 else 5000) }.exceptionOrNull()
            assertTrue("Unexpected error $message", message is IllegalArgumentException || message is ChatProblem)
            return scripted.requests
        }
        assertEquals(1,rejects("\u0001".repeat(384),1)); assertEquals(4,rejects("中".repeat(384),4))
        assertEquals(2,rejects("short",2,duplicate=true)); assertEquals(1,rejects("small",1,timeout=true)); assertTrue(store.state().queue.isEmpty())
    }
}
